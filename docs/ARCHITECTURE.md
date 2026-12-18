# LinkPulse architecture

Phase 1 defines the build and application boundaries. The following diagram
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

### Phase 1 build baseline

Use JDK 21 and run `./mvnw clean verify` (PowerShell: `.\mvnw.cmd clean verify`).
The [Maven Wrapper](https://maven.apache.org/wrapper/) 3.3.4 scripts pin
[Maven 3.9.16](https://maven.apache.org/docs/3.9.16/release-notes.html) and
verify the distribution checksum on download. The first build needs network
access for Maven and dependencies.

The [Spring Boot 4.2.1 parent](https://spring.io/blog/2026/12/17/spring-boot-4-2-1-available-now/)
manages the Web MVC, Actuator and test starters, including Spring Framework
7.1.1, Tomcat 11.0.30 and JUnit Jupiter 6.1.3. The toolchain meets the
[Spring Boot requirements](https://docs.spring.io/spring-boot/4.2/system-requirements.html).

### Run a service locally

Build an individual module with `./mvnw -f <module>/pom.xml clean verify`.
Run `java -jar <module>/target/<module>-0.1.0-SNAPSHOT.jar`, replacing
`<module>` in both places. On Windows use `.\mvnw.cmd` for the build.
Check `GET /actuator/health` on the selected port. No database, broker or
container runtime is required. The context tests use random ports and
exclude Mockito because they exercise the real embedded server.

| Module | Default port | Environment override |
| --- | --- | --- |
| `link-service` | 8080 | `LINK_SERVICE_PORT` |
| `analytics-service` | 8081 | `ANALYTICS_SERVICE_PORT` |

### Data ownership

| Module | Exclusive responsibilities in the MVP |
| --- | --- |
| `link-service` | Validate destinations, allocate unique codes, store and retrieve links, resolve redirects and publish events. Enforce code uniqueness in the links database. |
| `analytics-service` | Consume events, store them once per ID, aggregate by code and serve counts from the analytics database. |

Keep request handling stateless across replicas. Each service's replicas
share its own PostgreSQL database. Changes cross boundaries via explicit
contracts. No cross-database joins or synchronous analytics calls are needed.

## Planned redirect contract

For a successfully resolved request, Link will generate one event. Example
wire payload (illustrative values):

```json
{
  "eventId": "75d70e80-1b71-4d36-b597-41b839d38154",
  "code": "L9p4aZ",
  "eventType": "redirect.requested.v1",
  "occurredAt": "2026-12-18T12:34:56Z"
}
```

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
