# Run LinkPulse with Docker Compose

Use Docker Desktop with Linux containers or a Linux Docker Engine with
BuildKit and the Compose plugin. Run commands from the repository root.
The first build needs network access to the image registry, Ubuntu package
repositories and Maven Central. Local Java and Maven are optional for Compose.

## Configure and start

Use a fresh project directory or check which volumes already belong to your
Compose project. This PowerShell 7 example creates a local file with three
different passwords and refuses to overwrite an existing file.

```powershell
if (Test-Path -LiteralPath .env) { throw 'Keep the existing .env and check its settings' }
Get-Content .env.example | ForEach-Object {
    if ($_ -match '_PASSWORD=$') {
        $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    } else { $_ }
} | Set-Content -Encoding utf8NoBOM .env
docker compose config --quiet
docker compose up --build -d
docker compose ps
```

Alternatively copy `.env.example` to `.env` and fill in all three passwords.
Keep this file private. The shell can override values in the file. Avoid
printing interpolated Compose configuration or full container inspections.
Environment values are visible to people with Docker access. Use these
credentials only in a trusted local development environment.

| Variables | Purpose |
| --- | --- |
| `LINK_DB_NAME`, `LINK_DB_USERNAME`, `LINK_DB_PASSWORD` | Links database, initialization role and password |
| `ANALYTICS_DB_NAME`, `ANALYTICS_DB_USERNAME`, `ANALYTICS_DB_PASSWORD` | Separate analytics database and role |
| `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD`, `RABBITMQ_VHOST` | Broker account and virtual host (default `/`) shared by both clients |
| `GATEWAY_HTTP_PORT` | Nginx on IPv4 loopback, default 8080 |
| `RABBITMQ_MANAGEMENT_PORT` | Management UI, default 15672 |
| `LINK_PUBLIC_BASE_URL` | Optional external URL used in link representations, defaults to `http://localhost` with the gateway port |

Compose requires nonempty usernames and passwords. Use simple database
identifiers and distinct database users. Each PostgreSQL initialization
role has administrative privileges inside its own instance. The local
RabbitMQ account also has management access. Production would require
separate provisioning and narrower permissions.

Keep the same project name, database names, virtual host and credentials
when reusing data. Initialization values apply to empty volumes. Editing
the file alone will not rotate stored credentials. Back up first and use
the respective database or broker administration tools to change existing
accounts, then update the client settings and recreate the affected services.

Wait for all six containers to be healthy. To wait in the startup command,
append `--wait --wait-timeout 120`. Open [RabbitMQ Management](http://127.0.0.1:15672)
using the configured broker account. Change the port in this URL if needed.
Use [the gateway](http://localhost:8080/healthz) for both [APIs](MVP.md).
When upgrading a Phase 5 .env file, replace LINK_HTTP_PORT and
ANALYTICS_HTTP_PORT with GATEWAY_HTTP_PORT. Leave LINK_PUBLIC_BASE_URL
empty for automatic derivation. If set explicitly, update it whenever
the public address changes. For example, use http://localhost:9080 when
GATEWAY_HTTP_PORT=9080. Recreate the affected services with Compose.

## Image builds

Build either image independently from the root if needed.

```powershell
docker build -f link-service/Dockerfile -t linkpulse-link:local .
docker build -f analytics-service/Dockerfile -t linkpulse-analytics:local .
```

The two Dockerfiles pin the [Temurin 21.0.13.1+2 release](https://github.com/adoptium/temurin21-binaries/releases/tag/jdk-21.0.13.1%2B2)
on Ubuntu Noble using the [official JDK and JRE images](https://hub.docker.com/_/eclipse-temurin)
and their manifest digests. The validated host uses 21.0.2. Both target
Java 21. CI selects the latest available Temurin 21 patch and logs its
version. The older local runtime is a development constraint. Refresh tags
and digests together when applying future updates.

The build stage installs unzip so the Linux Wrapper downloads the ZIP
matching the project's SHA-256. It runs Maven 3.9.16 against the selected
child POM with a locked BuildKit Maven cache. Only packaging skips tests.
Run the [host regression](ARCHITECTURE.md#build-baseline) separately with
Docker available. No Docker socket or prebuilt artifacts enter the build.
A root allowlist and explicit COPY paths exclude local credentials, notes,
tests, Git history and target directories. The exact executable JAR path
must be updated with project version changes.

The runtime uses the JRE, a root-owned read-only-to-the-application JAR in
`/app`, UID/GID 10001 and a direct Java entrypoint. The same image supports
independent startup with the database and broker variables documented in
[Architecture](ARCHITECTURE.md). Compose sets `-XX:ActiveProcessorCount=2`
per JVM to size CPU-dependent JVM defaults on larger developer machines.
This does not enforce a CPU quota. There are no fixed memory caps.
Monitor actual use with `docker stats --no-stream`. Cache and volume sizes
can increase over time.

## Connectivity and persistence

Compose creates project-scoped networks and volumes. Service names resolve
through Docker DNS. No fixed container names, addresses or host database
ports are required.

| Service | Networks | Container port | Named volume and path |
| --- | --- | --- | --- |
| nginx | gateway | 8080 | Read-only configuration at `/etc/nginx/nginx.conf` |
| link-service | links, messaging, gateway | 8080 | Stateless |
| analytics-service | analytics, messaging, gateway | 8081 | Stateless |
| links-db | links | 5432 | links-data at `/var/lib/postgresql/data` |
| analytics-db | analytics | 5432 | analytics-data at `/var/lib/postgresql/data` |
| rabbitmq | messaging | 5672, 15672 | rabbit-data at `/var/lib/rabbitmq` |

Both database networks are internal. Each app gets only its own JDBC URL
and credentials. Flyway manages schema changes. The shared messaging
network keeps the topology small and allows both applications to resolve
each other, although the business flow uses RabbitMQ alone. The databases
do not join this network. Only Nginx and the management UI are published
on IPv4 loopback. The gateway network links Nginx to the application
replicas. The gateway has no membership in messaging or database networks.
There is no direct-port override. Use Compose exec for internal diagnostics.
See [gateway and scaling](SCALING.md) for replica commands and tradeoffs.

RabbitMQ uses the stable hostname `rabbitmq` so its [node identity](https://hub.docker.com/_/rabbitmq)
continues to address the same on-disk state across recreation. The apps
declare [durable routes](ARCHITECTURE.md#rabbitmq-setup). Broker persistence
protects already queued persistent messages under controlled recreation.
It cannot recover an event that never reached the broker.

## Health and startup

Each application waits for its database and broker via
[service_healthy](https://docs.docker.com/compose/how-tos/startup-order/).
The PostgreSQL check uses TCP to avoid accepting the initialization-only
socket. The broker check verifies its AMQP listener. These checks leave
credential verification and schema migration to the applications.

| Container check | Interval | Timeout | Start period | Retries |
| --- | --- | --- | --- | --- |
| PostgreSQL `pg_isready` | 10 s | 5 s | 20 s | 5 |
| RabbitMQ `rabbitmq-diagnostics -q check_port_listener 5672` | 15 s | 10 s | 30 s | 5 |
| Nginx `wget` to local `/healthz` | 10 s | 5 s (3 s wget timeout) | 5 s | 3 |
| Applications `curl` to HTTP readiness | 15 s | 5 s (4 s curl deadline) | 45 s | 3 |

Nginx initially waits for both applications to be healthy. Its own probe
checks the HTTP listener only. Docker status does not control DNS membership
or actively probe the upstreams on behalf of Nginx.

The application images enable [Actuator health groups](https://docs.spring.io/spring-boot/reference/actuator/endpoints.html)
on the application port. They use the curl supplied by the JRE image.

| Path | Meaning |
| --- | --- |
| `/actuator/health/liveness` | Spring livenessState, independent of external dependencies |
| `/actuator/health/readiness` | readinessState and db, the Docker check for primary HTTP service |
| `/actuator/health/database` | Local database connectivity |
| `/actuator/health/broker` | RabbitMQ connectivity |
| `/actuator/health` | Aggregate dependency health including RabbitMQ |

With the broker down after startup, broker and aggregate health report
DOWN. A live app with a healthy database can still redirect or read stored
statistics. New publications can be lost and consumption pauses. Allow each
client time to reconnect. With its database down, the affected service loses
readiness while it may remain live. Probe status does not guarantee that
a particular message was delivered. Compose startup conditions provide
neither continuous reconciliation nor host or broker failover.

Stopping all Analytics processes lets routed messages wait in RabbitMQ.
Stopping only analytics-db leaves the consumer active. Three failed
attempts on a transient error exhaust a delivery. Check the main queue
and its `.dead` queue in RabbitMQ Management. Under the tested conditions
the latter holds rejected events after the database returns. They are
absent from statistics until a controlled replay. Investigate the cause
before any manual replay. Restoring RabbitMQ cannot reconstruct events
that never reached it.

With links-db stopped in the isolated check, Link stays live and its
readiness and database probes report DOWN. Link creation, metadata and
redirect requests return a generic 500 through Nginx while Analytics
remains available. The [database timeouts](ARCHITECTURE.md#database-timeouts)
let connection acquisition fail within the probe and proxy budgets in
this scenario. Other failures can still produce gateway timeouts. A
client timeout does not tell you whether a write committed.

## Continuous integration

[LinkPulse CI](../.github/workflows/ci.yml) targets Ubuntu 24.04 for
pushes and pull requests to main and manual runs. It checks Docker,
Compose and PowerShell 7.5+, validates [both contracts](MVP.md#mvp-http-contract),
builds with `./mvnw --batch-mode --no-transfer-progress clean verify`,
checks both executable JARs and runs the default Compose procedure below.
Testcontainers requires a working Docker daemon before the Maven build.

Select **Run workflow** with **extended** enabled to run the packaged
messaging and [scaling checks](SCALING.md#reproducible-verification)
sequentially after the default checks. Inspect the run and its five-day
artifact for Surefire text reports and step logs. A failed check still
fails the job when diagnostic collection succeeds.

## Verification and shutdown

Check gateway availability and internal application health separately.
Adjust the gateway port if needed.

```powershell
Invoke-RestMethod http://localhost:8080/healthz
docker compose exec -T link-service curl -fsS http://127.0.0.1:8080/actuator/health/readiness
docker compose exec -T analytics-service curl -fsS http://127.0.0.1:8081/actuator/health
docker compose ps
docker compose stats --no-stream
```

For a repeatable functional test run the following from the root with
PowerShell 7.5 or newer. It requires Docker and creates a separate project.
It does not need an existing stack, a local .env or host JARs.

```powershell
pwsh -NoProfile -File scripts/verify-compose.ps1
```

Run `pwsh -NoProfile -File scripts/verify-compose.ps1 -Scaling` separately
for the two-replica scenario. Both modes use the gateway for application
requests and the disposable metrics override for internal diagnostics.
Normal startup exposes only health endpoints on the application ports.

The default test chooses temporary ports and credentials. On a dedicated
link it stops analytics-db, verifies three redirects, six retries and
three distinct rejected messages, then restores the database. It checks
that only a new redirect increments the count and the same events remain
in the DLQ. It separately stops links-db, checks readiness within four
seconds and validates all three 500 responses. After recovery it checks
that the failed creation left no link and the failed redirect added no
event. The following flow checks Flyway, network membership, mounts,
published ports, link creation and metadata,
zero initial analytics, a 302 with the exact Location without following
it, and an eventual count of one. It recreates both applications, stops
Analytics, checks three queued events across broker recreation and waits
for four records. It exercises broker and database outages, verifies
post-recovery publication and expects five records after a full down/up.
The final cleanup removes the disposable project's containers, networks,
local application images and only the named volumes matching its project
and volume labels. If interrupted, inspect the printed project name and
resource labels before any cleanup. The test is separate from Maven tests
and Phase 8 manual acceptance.

For normal operation use `docker compose stop` and `docker compose start`
to keep containers. Use `docker compose down` to remove containers and
networks while retaining named data volumes, then `docker compose up -d`
to recreate them. Do not use the volume deletion flag on a stack with
data you want to keep. Named volumes on one host still require backups.

## Deferred operations

The local stack relies on manual restarts. PostgreSQL and RabbitMQ use
version tags. Additional digest pinning, automated dependency and image
scanning, separate migration and runtime roles, narrower RabbitMQ grants
and network hardening are future work. Selective advisory review does
not establish that the stack is free of vulnerabilities.

Queue alerts, replay tooling and advanced recovery strategies need
operational policies before adoption. Revisit a transactional outbox
only if delivery requirements change. Assess performance and concurrency
with representative workloads before changing aggregation or moving to
multi-host orchestration such as Docker Swarm or Kubernetes.
