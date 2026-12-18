# LinkPulse architecture

Each application owns a separate PostgreSQL database. The following diagram
shows the **target MVP**, including infrastructure and routes for later phases.
See the [MVP checklist](MVP.md) for observable behavior.

```mermaid
flowchart LR
    Client --> N[Nginx]
    N -->|Links and redirects| L[Link Service replicas]
    N -->|Statistics| A[Analytics Service replicas]
    L --> LD[(Links PostgreSQL)]
    L -->|Redirect requested| Q[RabbitMQ]
    Q -->|Competing consumers| A
    A --> AD[(Analytics PostgreSQL)]
```

## Build and ownership

The root Maven POM aggregates builds and manages dependencies. Each child
produces its own executable JAR. There is no shared domain or persistence
module. Neither application depends on the other's classes or credentials.

### Build baseline

Use JDK 21 and run `mvn clean verify` or `./mvnw clean verify`
(PowerShell: `.\mvnw.cmd clean verify`). Verification requires a running
Docker Engine. Testcontainers starts a separate database and RabbitMQ
broker for each service's test context.
The [Maven Wrapper](https://maven.apache.org/wrapper/) 3.3.4 scripts pin
[Maven 3.9.16](https://maven.apache.org/docs/3.9.16/release-notes.html) and
verify the distribution checksum on download. The first build needs network
access for Maven and dependencies.

The [Spring Boot 4.2.1 parent](https://spring.io/blog/2026/12/17/spring-boot-4-2-1-available-now/)
manages the Web MVC, Actuator and test starters, including Spring Framework
7.1.1, Tomcat 11.0.30 and JUnit Jupiter 6.1.3. The toolchain meets the
[Spring Boot requirements](https://docs.spring.io/spring-boot/4.2/system-requirements.html).

### Run a service locally

Build a module with `mvn -f <module>/pom.xml clean verify` or
`./mvnw -f <module>/pom.xml clean verify`.
Run `java -jar <module>/target/<module>-0.1.0-SNAPSHOT.jar`, replacing
`<module>` in both places. On Windows use `.\mvnw.cmd` for the build.
Check `GET /actuator/health` on the selected port. Run PostgreSQL through
Docker. Supply a separate database and role to each process through the
environment. Grant each role access only to its own database, including
permission to migrate its schema.

| Module | JDBC URL example | Credentials |
| --- | --- | --- |
| Link | `LINK_DB_URL=jdbc:postgresql://localhost:5432/links` | `LINK_DB_USERNAME`, `LINK_DB_PASSWORD` |
| Analytics | `ANALYTICS_DB_URL=jdbc:postgresql://localhost:5433/analytics` | `ANALYTICS_DB_USERNAME`, `ANALYTICS_DB_PASSWORD` |

Boot manages Spring Data JPA, the PostgreSQL driver and Flyway including
the PostgreSQL module. Tests use a Spring-managed Testcontainers instance
of `postgres:17.12-alpine` shared by the cached application context.

| Module | Default port | Environment override |
| --- | --- | --- |
| `link-service` | 8080 | `LINK_SERVICE_PORT` |
| `analytics-service` | 8081 | `ANALYTICS_SERVICE_PORT` |

### RabbitMQ setup

Both services use the Boot 4.2.1 RabbitMQ starter (Spring AMQP 4.2.1,
AMQP 0-9-1 Java client 5.37.1). Tests use Testcontainers RabbitMQ 2.0.5
and the official `rabbitmq:4.4.2-management-alpine` image. Set
`RABBITMQ_USERNAME` and `RABBITMQ_PASSWORD` for a provisioned account.
Set `RABBITMQ_HOST` (default localhost), `RABBITMQ_PORT` (5672) and
`RABBITMQ_VHOST` (/) for each process. Use the same virtual host and
grant topology configuration permissions in addition to appropriate
read/write permissions.

Both applications declare identical durable direct exchanges and durable,
non-exclusive queues with Spring RabbitAdmin when their connections open
or reopen. This small duplication lets either application start first.
Deployment must keep names and queue arguments compatible. Provisioning
only from the consumer would leave early sends without a binding.

| Direct exchange | Routing key | Destination queue |
| --- | --- | --- |
| `linkpulse.events` | `redirect.requested.v1` | `linkpulse.analytics.redirect.requests.v1` |
| `linkpulse.events.dead` | `redirect.requested.v1` | `linkpulse.analytics.redirect.requests.v1.dead` |

The main queue dead-letters rejected messages to the second exchange
with the fixed v1 key. No automatic route back exists. Inspect the dead
queue before any manual replay. Monitor its size and broker disk capacity.
There is no multi-node failover or guaranteed dead-letter transfer.

### Data ownership

| Module | Exclusive responsibilities in the MVP |
| --- | --- |
| `link-service` | Validate destinations, allocate unique codes, store and retrieve links, resolve redirects and publish events. Enforce code uniqueness in the links database. |
| `analytics-service` | Consume events, store them once per ID, aggregate by code and serve counts from the analytics database. |

Keep request handling stateless across replicas. Each service's replicas
share its own PostgreSQL database. Changes cross boundaries via explicit
contracts. No cross-database joins or synchronous analytics calls are needed.

## Link persistence (Phase 2)

Flyway owns schema changes. `V1__create_links.sql` creates `links` with
an eight-character primary key using the case-sensitive C collation, a
required destination of up to 2,048 characters and a required
`timestamptz` generated by PostgreSQL and mapped to Java `Instant`.
Hibernate validates the schema at startup. The database persists
independently of the application process.

Each creation samples eight characters independently from A–Z, a–z and
0–9 with SecureRandom. A transaction inserts directly with
`ON CONFLICT (code) DO NOTHING`. Only a zero row count triggers another
draw. After five total attempts, allocation fails. Other database errors
abort the transaction. A successful insertion reads back the stored row,
including the database timestamp. There is no update operation.

## Analytics event model (Phase 3)

Analytics models a valid redirect request with a producer-supplied UUID,
an eight-character case-sensitive ASCII alphanumeric code, the domain type
`REDIRECT_REQUESTED` and an `Instant` for the occurrence. All are required.
Analytics retains that identity on retry. The timestamp represents when
Link processed the request, independent of when Analytics receives it.
A request gives no evidence that the destination was visited.

### Independent storage

Flyway migration `V1__create_redirect_events.sql` creates `redirect_events`.
The UUID `event_id` is the primary key. The required `code` uses varchar(8),
the C collation and an ASCII format check. The required `occurred_at` uses
timestamptz with PostgreSQL microsecond precision. No processing clock
supplies a default. Every row represents the single supported event type,
so no type discriminator is needed. There is no link foreign key or lookup.
Hibernate validates the mapping. Analytics can start with Link offline.

### Registration and commit boundary

Call `AnalyticsService.register` through the Spring service bean. It runs
an independent transaction and attempts one insert with
`ON CONFLICT (event_id) DO NOTHING`. The primary key arbitrates races even
across separate processes. The first committed row wins. A repeated ID
returns `DUPLICATE` even if its code or time differs. Analytics neither
overwrites the original nor counts the conflicting payload. Different IDs
count separately even when the remaining fields match.

The caller receives `REGISTERED` or `DUPLICATE` after commit. Failure to
commit propagates an exception. A caller rollback cannot undo this write.
Call directly without an outer database transaction where possible to avoid
holding another connection. A future consumer can acknowledge after a
successful return. Phase 3 only registers events through the application
layer and has no transport or public ingestion API.

### Decision: aggregate the recorded events

Retain the proposed single-query approach for this local MVP. Analytics
calculates both values from the same database snapshot:

```sql
SELECT COUNT(*), MAX(occurred_at)
FROM redirect_events
WHERE code = :code
```

The result maps to a Java `long` and a nullable `Instant`. A valid code
without rows yields zero and null. Out-of-order arrivals cannot move the
maximum backward. Writers that commit after the query snapshot become
visible on a later read. The primary key prevents duplicate contributions.

| Option | Reads | Concurrent writes and maintenance |
| --- | --- | --- |
| Selected: aggregate events | One statement with no summary drift. Exact counting requires work proportional to the matching history, potentially more with a table scan. | A single insert maintains the event row and indexes. Replicas share the same uniqueness constraint. No summary to rebuild. |
| Alternative: summary row per code | A keyed read could avoid recounting long histories. | Keep the same event table for idempotency. Only a successful insert may increment the counter and advance the maximum, in the same transaction. Popular codes contend on a shared row. Add storage, migration, backfill and reconciliation logic. |

The B-tree on `(code, occurred_at)` places matching codes together and
contains the timestamp needed by the aggregate. It costs storage and
index maintenance on writes. PostgreSQL chooses the actual access path.
There is no measured workload or latency target justifying the extra
summary logic. Adding application replicas does not remove the shared
database read cost. Revisit with measured per-code volumes, query plans
and latency before introducing another persisted representation.

## Redirect contract (Phase 4)

See the [v1 event contract](REDIRECT_EVENT.md) and its canonical fixture.
The routing key identifies the version. The JSON type is `REDIRECT_REQUESTED`.

The ID identifies the request event across retries. Two requests for the
same code have separate IDs. The UTC instant records when Link processed the
request. The event omits destination and client details.

1. Link resolves the code and prepares the 302. Submit publication without
   blocking to a bounded in-memory worker queue. If full, record the drop
   and return the redirect. No broker I/O or consumer wait on the HTTP thread.
2. Target one best-effort attempt with a one-second end-to-end publication
   deadline from enqueue, including connection, send and confirm. Expire stale
   work, bound worker capacity and I/O waits, and avoid unbounded retries.
   Use persistent messages, durable routing and a durable queue. Request
   publisher confirms and mandatory returns to detect unroutable messages.
   Record returns, negative confirms, timeouts and failures. A confirm alone
   does not prove routing or consumption.
3. Analytics replicas compete on the same queue. Persist each event in a
   transaction with a database unique constraint on event ID. Use an atomic
   insert with conflict handling so racing deliveries cannot inflate counts.
   Count stored rows by code. Acknowledge only after commit, including a
   confirmed duplicate. A crash between commit and acknowledgement is safe
   on redelivery.
4. Limit transient consumer retries with backoff, then dead-letter exhausted
   or malformed messages for inspection. Avoid immediate requeue loops.

Consumer downtime allows routed messages to wait in RabbitMQ. Statistics
are eventually consistent. A process crash before publication, queue
saturation or broker outage can lose events. A timeout may leave the
publication outcome unknown. A transactional outbox could improve recovery
later and is outside the MVP.

## Scaling and availability

| Concern | Target and boundary |
| --- | --- |
| Horizontal scaling | Docker Compose runs multiple instances of either service on **one host**, using internal ports without per-replica host port conflicts. |
| HTTP load balancing | Nginx routes by path, dynamically refreshes replica addresses through Docker DNS and distributes HTTP requests across available instances. |
| Asynchronous distribution | RabbitMQ dispatches queued work to competing consumers. Redelivery is possible. HTTP balancing does not control this distribution. |
| Cluster orchestration | Scheduling and rescheduling across hosts are outside the MVP. Swarm, Kubernetes and cloud deployment are future options. |
| High availability | Multiple application replicas still share host, proxy, broker and database failure points. Independent failure domains and failover would require additional design. |
