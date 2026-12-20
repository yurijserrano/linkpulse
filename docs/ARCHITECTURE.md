# LinkPulse architecture

Each application owns a separate PostgreSQL database. The diagram shows
the local Compose stack with manually scaled application pools.
See the [MVP checklist](MVP.md) for observable behavior.

The [Compose stack](DOCKER.md) starts one container per application by
default. [Nginx and scaling](SCALING.md) describes the public routes and
the two-replica verification, including the difference between HTTP
distribution and competing consumers.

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

### Database timeouts

Both services use a 2,000 ms Hikari connection acquisition timeout.
This bounds the caller's wait for a pool connection. The PostgreSQL
driver uses a 2 s connect timeout for opening a socket and a 5 s socket
timeout for reads. Neither value defines a query or transaction deadline.
The pool can open connections independently of a waiting request.
Nginx allows 10 s of inactivity between upstream reads. These limits
do not add up to an overall HTTP deadline. Multiple database operations,
commit and network delays can all affect the observed duration.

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
holding another connection. The RabbitMQ listener follows this rule.
There is no public ingestion API.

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

### Bounded best-effort publication

After resolving a valid GET and preparing its 302, Link creates a UUID and
captures UTC time at microsecond precision. It submits one task without
waiting for the network. This preserves HTTP availability when the broker
is down. Neither side can assume which completes first, the HTTP response
or the database write.

| Resource | Limit per Link process |
| --- | --- |
| Dispatcher | One worker, 64 waiting events, immediate rejection on overflow. No caller execution. |
| Send executor | One worker and one waiting task. A stuck send cannot spawn more workers. |
| Attempt | One second from submission on a monotonic clock, shared across queue time, send and confirm. No resend. |
| AMQP connection | 400 ms connect, 500 ms handshake, 500 ms channel RPC, requested heartbeat 10 s. |
| Channels and network | Four cached channels, 200 ms checkout, one NIO thread, 64 write slots and 100 ms write enqueue timeout. |

A startup connection attempt triggers declarations. Later sends can reconnect.
The dispatcher skips expired work. The sender rechecks after acquiring a
channel. The dispatcher requests cancellation on send timeout. These limits
bound the wait for results, without guaranteeing that in-flight I/O stops
or that a timed-out message cannot arrive. Serial confirmation limits
throughput and queued events may expire behind a slow send. A synchronous
send would move that delay onto every HTTP request.

Link uses persistent JSON, UUID message IDs, mandatory routing and
[correlated confirms and returns](https://docs.spring.io/spring-amqp/reference/amqp/template.html).
The Micrometer counter `linkpulse.redirect.publication` distinguishes outcomes.

- `submitted` means local admission. `discarded` counts queue rejections.
- `routed` requires a broker ACK and no return. It indicates at least one
  route, without identifying the queue or proving consumption. An
  `unroutable` return takes precedence over ACK. A negative confirm is `nack`.
- `expired`, `send-failed`, `interrupted`, `send-timeout` and `confirm-timeout`
  end the attempt. Workers log unsuccessful outcomes with the event ID.
  Overflow uses a counter to avoid logging on the request path.

### Consumption and failure policy

One listener per Analytics process consumes raw messages with prefetch four
and batch size one. It checks content type, routing key and JSON before
calling the existing service. Spring AMQP AUTO mode acknowledges after the
listener returns successfully. Broker auto-ack is disabled. There is no
surrounding transaction. Each REQUIRES_NEW call uses one database connection
and releases it before retry or acknowledgement. Manual acknowledgements
would add channel handling without changing this commit boundary.

Both REGISTERED and DUPLICATE complete successfully. A crash after commit
and before acknowledgement can cause redelivery. The primary key makes
that replay safe. The `linkpulse.redirect.consumption` counter records
registration, duplicates, retries and rejection reasons.

- Retry transient data access, resource or transaction creation failures
  and SQLSTATE classes 08, 40, 53 or 57P01–57P03. Allow three attempts per
  delivery, waiting 100 then 200 ms outside the transaction. Pool acquisition
  and PostgreSQL connection timeouts are two seconds each, socket timeout
  five seconds. Backoff occupies the single consumer but needs no retry queues.
- Reject malformed, unsupported, invalid or permanently failing deliveries
  immediately. Reject exhausted or interrupted attempts too. No immediate
  requeue. Use the dead-letter route above and log reasons without payloads.
  Broker connection recovery is separate, with a five-second listener
  recovery interval.

### Availability and verification

Statistics are eventually consistent. When all consumers stop, routed
messages can wait for a consumer to return. Losing database readiness
does not stop a running listener. It can exhaust all three attempts on
each delivery and reject it without requeue. With the dead-letter route
available, the event remains in the DLQ for inspection. Restoring PostgreSQL
only enables subsequent processing. Any controlled replay must preserve the
original event ID and occurrence time.

Saturation, process termination and broker outages can lose requests.
Reconnection enables new sends without replaying lost work. Possible broker
redelivery and idempotent registration do not guarantee end-to-end delivery.
There is no exactly-once delivery or guaranteed delivery across failures.
A transactional outbox remains future work. Both aggregate Actuator health
checks include RabbitMQ. A DOWN result can coexist with working HTTP routes
and should be interpreted separately from process liveness.

After either full build, with Docker running and JAVA_HOME pointing to JDK
21, run `pwsh -NoProfile -File scripts/verify-messaging.ps1` from the root
on Windows or Linux with PowerShell 7.5 or newer. The script starts both JARs on
loopback, each with a separate temporary PostgreSQL container. It creates
an isolated management broker and an extra test binding to compare the
actual event time against the API. Bounded checks cover a backlog before
Analytics starts, exact 302 destinations, exclusion of non-redirects,
counts, duplicate acknowledgements and broker stop/start. It stops its
processes and containers on exit. Logs remain under each module's target
directory until the next clean.

## Scaling and availability (Phase 6)

| Concern | Behavior and boundary |
| --- | --- |
| Horizontal scaling | Docker Compose runs multiple instances of either service on **one host**, using internal ports without per-replica host port conflicts. |
| HTTP load balancing | Nginx routes by path, dynamically refreshes replica addresses through Docker DNS and distributes HTTP requests across available instances. |
| Asynchronous distribution | RabbitMQ dispatches queued work to competing consumers. Redelivery is possible. HTTP balancing does not control this distribution. |
| Cluster orchestration | Scheduling and rescheduling across hosts are outside the MVP. Swarm, Kubernetes and cloud deployment are future options. |
| High availability | Multiple application replicas still share host, proxy, broker and database failure points. Independent failure domains and failover would require additional design. |
