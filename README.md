# LinkPulse

Shorten an HTTP or HTTPS URL, inspect its destination and see how many
redirect requests have been recorded. LinkPulse is a Java backend portfolio
project that began with a Docker and microservices challenge. This first
MVP runs on one development machine.

The central design question is what happens when counting a redirect
becomes impossible. **Link Service can still return a 302 while Analytics
Service is offline.** A queued event may be counted later. A publication
that never reaches the broker can leave the count permanently short.

## 🧭 Architecture

```mermaid
flowchart TB
    C[Client] -->|HTTP| N[Nginx gateway]
    N -->|Create, read, redirect| L[Link Service]
    N -->|Read statistics| A[Analytics Service]
    L -->|SQL| LD[(Links PostgreSQL)]
    A -->|SQL| AD[(Analytics PostgreSQL)]
    subgraph B[RabbitMQ]
        X[Direct exchange] -.-> Q[Redirect queue]
        Q -.->|Rejected| DX[Dead-letter exchange]
        DX -.-> D[Dead-letter queue]
    end
    L -.->|Publish| X
    Q -.->|Deliver| A
```

Solid arrows show synchronous requests. Dotted arrows trace the event path.
A GET redirect submits work locally without waiting for a consumer.
A HEAD request reads the same destination without publishing.

- **Link Service** validates the destination without fetching it, assigns
  an eight-character case-sensitive code and persists the mapping.
- **Analytics Service** commits one event per UUID before acknowledgment.
  Redelivery of the same ID cannot increment the count again. A query
  computes the count and latest event time from that service's records.
- **RabbitMQ** routes persistent [v1 events](docs/REDIRECT_EVENT.md).
  Consumers retry transient failures up to three attempts in total.
  Rejected deliveries, including exhausted retries, go to the dead-letter
  queue (DLQ). Restoring the database does not replay them.
- **Nginx** routes HTTP by path and balances requests across replicas
  discovered through Docker DNS. RabbitMQ distributes queue work separately.
- **Docker Compose** starts six containers by default. The gateway network
  joins Nginx to both services. A messaging network joins both to RabbitMQ.
  Two internal networks isolate the PostgreSQL instances. Each service
  runs Flyway against its own database. Three named volumes retain the two
  databases and broker state across container recreation.

The [architecture guide](docs/ARCHITECTURE.md) covers the Java 21 and
Spring Boot 4.2.1 applications, JPA, database constraints and messaging
tradeoffs. The [Compose file](compose.yaml) uses PostgreSQL 17.12,
RabbitMQ 4.4.2 and Nginx 1.30.9.

## 🚀 Start locally

Use Git and Docker Desktop in Linux container mode or Docker Engine with
BuildKit and a recent Compose plugin supporting `--wait`. The first build
needs internet access. Compose builds both services without a host JDK.
Commands below use PowerShell 7 and curl on Windows.

```powershell
git clone https://github.com/yurijserrano/linkpulse.git
Set-Location linkpulse
```

In a fresh checkout, create a private `.env` with three random passwords.
Keep the file for subsequent starts. Existing shell variables override it.

```powershell
if (Test-Path -LiteralPath .env) { throw 'Keep the existing .env and check its settings' }
Get-Content .env.example | ForEach-Object {
    if ($_ -match '_PASSWORD=$') {
        $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    } else { $_ }
} | Set-Content -Encoding utf8NoBOM .env
```

Alternatively copy [.env.example](.env.example) and set distinct random
values for `LINK_DB_PASSWORD`, `ANALYTICS_DB_PASSWORD` and `RABBITMQ_PASSWORD`.
Never commit the file or share resolved configuration. Changing it alone
does not rotate credentials in initialized volumes.

Only the gateway and RabbitMQ Management bind to host IPv4 loopback.
If a port is busy or reserved by Windows, set `GATEWAY_HTTP_PORT` or
`RABBITMQ_MANAGEMENT_PORT` before startup. Leave `LINK_PUBLIC_BASE_URL`
empty to derive it from localhost and the gateway port. Adjust the examples
and Postman environment to match. See [all settings](docs/DOCKER.md).

```powershell
docker compose config --quiet
docker compose up --build -d --wait --wait-timeout 120
docker compose ps
$base = 'http://localhost:8080'
curl.exe -fsS "$base/healthz"
```

Expect six healthy containers and `ok`. This checks the gateway listener.
Inspect application readiness separately.

## 🔗 Try a redirect

Keep the same PowerShell session. The escaped path, query and fragment
make it easy to check destination preservation.

```powershell
$body = @{ url = 'https://example.org/a%2Fb?q=x%20y#part' } | ConvertTo-Json
$link = Invoke-RestMethod -Method Post -Uri "$base/api/v1/links" -ContentType 'application/json' -Body $body
$code = $link.code
$link
Invoke-RestMethod "$base/api/v1/links/$code"
curl.exe -sSI "$base/r/$code"
Invoke-RestMethod "$base/api/v1/analytics/$code" | ConvertTo-Json
curl.exe -sSi "$base/r/$code"
Invoke-RestMethod "$base/api/v1/analytics/$code" | ConvertTo-Json
```

| Request | What to check |
| --- | --- |
| `POST /api/v1/links` | 201 with metadata in the body and the metadata URL in Location |
| `GET /api/v1/links/{code}` | 200 with code, url, shortUrl and createdAt |
| `HEAD /r/{code}` | 302 with the destination in Location and Cache-Control set to no-store. No event |
| `GET /r/{code}` | Same empty 302 response and a best-effort event submission |
| `GET /api/v1/analytics/{code}` | 200 with code, totalRedirects and lastRedirectAt |

The curl commands omit `-L` so the destination is never contacted. For a
fresh code expect zero and null after HEAD. After one GET, repeat **only**
the last query after a short delay. On a healthy stack expect one and a
UTC timestamp. A count measures recorded requests, regardless of whether
a browser reached the destination. Zero can also mean an unknown valid code.

Read the [Link](link-service/openapi.yaml) and
[Analytics](analytics-service/openapi.yaml) OpenAPI 3.1 contracts and
[HTTP rules](docs/MVP.md). A malformed code such as `short` returns 404
for link metadata and 400 for analytics. Application problems use
`application/problem+json`. Gateway errors can be HTML. Use JSON and
unique property names. A POST with an unsupported response format can
persist a link before returning 406. Check Location before retrying.

### Postman walkthrough

1. Import the [collection](postman/LinkPulse.postman_collection.json)
   and [environment](postman/LinkPulse-Local.postman_environment.json).
   Select **LinkPulse Local**. Set `baseUrl` to the public gateway URL
   without a trailing slash.
2. Run **Link lifecycle** in order or send its requests individually.
   **Create Short Link** replaces the environment's `code`. Keep the
   destination unchanged for the rest of that run. Both redirect requests
   disable automatic following.
3. Check the zero count before the GET redirect. Refresh **Get Link
   Analytics** to observe the eventual update. Its assertions allow delay.
   Run **Negative scenarios** independently to inspect three errors.

## 🩺 Inspect and scale

```powershell
docker compose exec -T link-service curl -fsS http://127.0.0.1:8080/actuator/health/readiness
docker compose exec -T analytics-service curl -fsS http://127.0.0.1:8081/actuator/health/broker
docker compose up -d --no-deps --no-recreate --scale link-service=2 --scale analytics-service=2 --wait --wait-timeout 120 link-service analytics-service
docker compose ps
```

Repeat the metadata and analytics reads. Match the response `X-Request-Id`
from `curl.exe -i` to upstream addresses in Nginx logs. Inspect consumers
and queue depth in [RabbitMQ Management](http://127.0.0.1:15672) with
the broker account from your local configuration. Application readiness
includes the database. Broker and aggregate health can be down while
readiness stays up. Actuator stays behind the gateway's route restrictions.

```powershell
docker compose logs --tail 20 nginx
docker compose up -d --no-deps --no-recreate --scale link-service=1 --scale analytics-service=1 --wait --wait-timeout 120 link-service analytics-service
docker compose down
```

Ordinary shutdown retains named volumes. **Adding `-v` deletes their data.**
See [scaling and transition behavior](docs/SCALING.md) before changing
replicas under traffic. Transient 502 and 504 responses are possible.

## 🧪 Build and verify

For host builds, install JDK 21 and keep Docker running for Testcontainers.
From the repository root choose one Maven entry point. Both installed
Maven and the Wrapper are supported. Wrapper 3.3.4 selects Maven 3.9.16.

| Entry point | Full build |
| --- | --- |
| Installed Maven | `mvn clean verify` |
| Wrapper on Linux or macOS | `./mvnw clean verify` |
| Wrapper on Windows | `.\mvnw.cmd clean verify` |

To build one module, insert `-f link-service/pom.xml` or
`-f analytics-service/pom.xml` before `clean verify`. Run builds sequentially.
JUnit tests cover HTTP contracts, persistence, concurrent writes and
messaging against real PostgreSQL and RabbitMQ containers.

Run these additional checks from the root with PowerShell 7.5+ after a
full build. The messaging script runs both local JARs. The Compose checks
use disposable projects with their own data, credentials and ports.

```powershell
pwsh -NoProfile -File scripts/verify-openapi.ps1
pwsh -NoProfile -File scripts/verify-messaging.ps1
pwsh -NoProfile -File scripts/verify-compose.ps1
pwsh -NoProfile -File scripts/verify-compose.ps1 -Scaling
```

[GitHub Actions](.github/workflows/ci.yml) runs on pushes and pull requests
to main. Standard CI checks OpenAPI, builds with the Wrapper, verifies
executable JARs and runs the default Compose checks on Ubuntu. Manual
dispatch with `extended` adds packaged messaging and scaling.

## 🛠️ Limits and next steps

This setup is for trusted local development and demonstrations. It has
no authentication or rate limiting. Bounded publication can lose events
under saturation, shutdown or broker failure. A timeout can leave delivery
uncertain. Publisher confirms cannot guarantee exactly-once delivery.
Durable queues on one broker provide no broker failover. Replica counts
do not guarantee equal work distribution or uninterrupted availability.

Future development toward a fuller URL-shortening platform will evaluate
a transactional outbox, stronger publication guarantees and controlled
DLQ replay. Other priorities include production observability, security
hardening, authentication, rate limiting, automated security and dependency
scans, and more resilient scaling transitions. Postman CLI or Newman could
extend CI. Docker Swarm is a possible first multi-host experiment, followed
by Kubernetes if orchestration requirements justify it.

## 🎓 Origin

The DIO challenge [Docker: Utilização Prática no Cenário de Microsserviços](https://github.com/denilsonbonatti/toshiro-shibakita)
inspired this project. LinkPulse independently applies those containerization
and microservice concepts to a Java URL shortener. See the [changelog](CHANGELOG.md)
for the first MVP.

## ⚖️ License

Copyright © 2026 Yuri Serrano. Original LinkPulse work is licensed under
the [GNU General Public License version 3 only](LICENSE) (`GPL-3.0-only`).

Third-party components retain their own licenses. See the Maven Wrapper
[Apache license](licenses/Apache-2.0.txt) and [notice](licenses/Maven-Wrapper-NOTICE.txt).
This release provides source only. Local executable JARs include AspectJ
Weaver under EPL-2.0. Review compatibility and redistribution permissions
before distributing combined binaries or container images.
