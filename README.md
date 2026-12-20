<p align="center">
  <img src="assets/java-project-mark.svg" alt="Java project mark with a stylized coffee cup" width="160" height="164">
</p>
<h1 align="center">LinkPulse</h1>
<p align="center">Java microservices for short links and event-driven redirect analytics, running on Docker Compose.</p>
<p align="center">
  <img src="https://img.shields.io/badge/Java-21-A24F00?style=for-the-badge&amp;labelColor=30363D" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring_Boot-4.2.1-327324?style=for-the-badge&amp;labelColor=30363D" alt="Spring Boot 4.2.1">
  <img src="https://img.shields.io/badge/Maven-3.9.16-C71A36?style=for-the-badge&amp;labelColor=30363D" alt="Maven 3.9.16">
  <img src="https://img.shields.io/badge/OpenAPI-3.1.0-357634?style=for-the-badge&amp;labelColor=30363D" alt="OpenAPI 3.1.0">
  <br>
  <img src="https://img.shields.io/badge/Docker-Compose-0865B5?style=for-the-badge&amp;labelColor=30363D" alt="Docker Compose">
  <img src="https://img.shields.io/badge/PostgreSQL-17.12-0F5176?style=for-the-badge&amp;labelColor=30363D" alt="PostgreSQL 17.12">
  <img src="https://img.shields.io/badge/RabbitMQ-4.4.2-B44200?style=for-the-badge&amp;labelColor=30363D" alt="RabbitMQ 4.4.2">
  <img src="https://img.shields.io/badge/Nginx-1.30.9-087338?style=for-the-badge&amp;labelColor=30363D" alt="Nginx 1.30.9">
  <br>
  <a href="https://github.com/yurijserrano/linkpulse/releases/tag/v0.1.0"><img src="https://img.shields.io/badge/Release-v0.1.0-546E7A?style=for-the-badge&amp;labelColor=30363D" alt="Release v0.1.0"></a>
  <a href="https://github.com/yurijserrano/linkpulse/actions/workflows/ci.yml?query=branch%3Amain"><img src="https://img.shields.io/badge/CI-GitHub_Actions-216E39?style=for-the-badge&amp;labelColor=30363D" alt="GitHub Actions runs on main"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPLv3-7356A8?style=for-the-badge&amp;labelColor=30363D" alt="Licensed under GPL-3.0-only"></a>
</p>

## 📖 Overview

LinkPulse turns a long URL into a shareable link with an eight-character, case-sensitive code. You can preview the destination, redirect a client, and see how many redirect requests have been recorded and when the latest one occurred.

**Link Service** resolves the destination and returns HTTP 302. **Analytics Service** records redirect events from RabbitMQ in the background. Each service has its own executable JAR, container image, and database, so you can deploy or scale one without rebuilding the other.

[Version 0.1.0](CHANGELOG.md) is the first MVP of this evolving Java portfolio project. LinkPulse independently applies the containerization concepts from DIO’s [Docker: Utilização Prática no Cenário de Microsserviços](https://github.com/denilsonbonatti/toshiro-shibakita) challenge.

## ✨ Features

- Create a short link for an HTTP or HTTPS URL and retrieve its stored metadata.
- Preview a redirect with HEAD or use GET to redirect and submit an analytics event.
- Query the recorded count and latest event time per code. Both services retain data across container recreation.
- Handle redeliveries by event ID, retry transient failures, and isolate rejected messages in a dead-letter queue (DLQ).
- Scale application replicas, balance HTTP requests, and check service health independently.
- Explore both OpenAPI contracts, structured HTTP errors, and a ready-to-run [Postman collection](#-postman-collection).
- Verify behavior with automated tests and standard or extended GitHub Actions runs.

## 🛠️ Technologies & Dependencies

The [parent POM](pom.xml) selects Java 21 and Spring Boot 4.2.1. The [Link](link-service/pom.xml) and [Analytics](analytics-service/pom.xml) modules use Spring Boot dependency management. Library versions below reflect the resolved MVP build.

| Application area | Technology | Role |
|---|---|---|
| HTTP | Spring Web MVC 7.1.1, Jakarta Validation | Map requests and validate link creation input |
| Persistence | Spring Data JPA 4.2.1, Hibernate ORM 7.4.18.Final | Store links, register events, and query statistics |
| Migrations | Flyway 12.11.0 | Apply each service’s schema changes at startup |
| Messaging | Spring AMQP 4.2.1 | Publish events and run RabbitMQ consumers |
| Diagnostics | Spring Boot Actuator, Micrometer | Expose internal health groups and record message outcomes |

| Infrastructure and tools | Purpose |
|---|---|
| Docker and Docker Compose | Build service images and manage a single-host stack |
| PostgreSQL 17.12, RabbitMQ 4.4.2, Nginx 1.30.9 | Persist data, route events, and balance HTTP requests |
| OpenAPI 3.1.0, Redocly CLI, Postman Collection v2.1 | Describe, lint, and exercise the HTTP contracts |
| JUnit Jupiter 6.1.3, Spring Boot Test, Testcontainers 2.0.5 | Test unit behavior and integration with real databases and brokers |
| Apache Maven 3.9.16, Maven Wrapper 3.3.4, GitHub Actions | Build locally and verify changes on Ubuntu |

## 🏗️ Architecture

```mermaid
flowchart TB
    C[Client] -->|HTTP| N[Nginx gateway]
    N -->|Links and redirects| L[Link Service]
    N -->|Statistics| A[Analytics Service]
    L -->|SQL| LD[(Links PostgreSQL)]
    A -->|SQL| AD[(Analytics PostgreSQL)]
    subgraph B[" "]
        X["RabbitMQ · Direct exchange"] -.-> Q[Redirect queue]
        Q -.->|Rejected| DX[Dead-letter exchange]
        DX -.-> D[Dead-letter queue]
    end
    L -.->|Publish| X
    Q -.->|Deliver| A
```

Solid arrows show synchronous HTTP and SQL requests. Dotted arrows trace the asynchronous [redirect event](docs/REDIRECT_EVENT.md).

1. Link Service looks up the code. For GET, it submits a publication task to a bounded local queue and returns the destination in `Location` without waiting for Analytics.
2. A worker publishes to `linkpulse.events`. RabbitMQ routes the event by `redirect.requested.v1` to the Analytics queue and delivers it to one consumer.
3. Analytics validates the message and commits the event before acknowledgment. Later reads compute the count and latest occurrence from the stored rows.

See the [architecture guide](docs/ARCHITECTURE.md) for transaction boundaries, publisher confirms, and failure handling.

## 🧩 Architecture, Design Patterns & Best Practices

### 🏛️ Architectural Patterns

| Pattern | Implementation |
|---|---|
| Microservices and database per service | Each application owns its migrations and credentials. Neither queries the other’s PostgreSQL instance. |
| Event-driven architecture | A versioned JSON contract connects the services without a synchronous call from Link to Analytics. |
| Layered architecture and Repository | Controllers handle HTTP, services coordinate transactions, and `LinkRepository` and `RedirectEventRepository` encapsulate database operations. |

### 📨 Messaging Patterns

| Pattern | Implementation |
|---|---|
| Producer–consumer | `RedirectPublisher` schedules work. `RabbitRedirectSender` sends the event. Analytics replicas compete for deliveries through `RedirectConsumer`. |
| Idempotent consumer | The event UUID is the primary key. PostgreSQL’s `ON CONFLICT (event_id) DO NOTHING` prevents a replay from adding another row, even across replicas. |
| Retry and dead-letter queue | Transient failures get up to three attempts in total. Permanent failures and exhausted deliveries go to the DLQ. |
| Eventual consistency | The statistics API reads committed events. A redirect can finish before the new count is visible. |

### 🔧 Engineering Practices

- **Dependency injection and validation.** Spring injects the repository and code generator into `LinkService`. `DestinationUrl` checks syntax without fetching the destination. A unique database constraint arbitrates code collisions.
- **API contracts.** Controller advice maps failures to RFC 9457 Problem Details. Static OpenAPI files document each operation. Nginx provides a request ID for log correlation.
- **Operations.** Environment variables configure the applications. Compose isolates database traffic, preserves volumes, and checks readiness. Nginx discovers replicas through Docker DNS.
- **Regression testing.** Both modules test the same [event fixture](docs/redirect.requested.v1.json). CI validates HTTP contracts, builds, and container behavior.

## 📂 Project Structure

```text
linkpulse/
├── .github/workflows/ci.yml       GitHub Actions
├── .mvn/wrapper/                  Maven distribution settings
├── analytics-service/             Event consumption and statistics API
│   ├── src/
│   ├── Dockerfile
│   ├── openapi.yaml
│   └── pom.xml
├── link-service/                  Link management and redirects
│   ├── src/
│   ├── Dockerfile
│   ├── openapi.yaml
│   └── pom.xml
├── docs/                          Contracts and operational guides
├── nginx/nginx.conf               Gateway routes and upstreams
├── postman/                       Collection and local environment
├── scripts/                       Contract and infrastructure checks
├── .env.example                   Configuration template
├── compose.yaml                   Local service topology
├── mvnw                           Unix Maven Wrapper
├── mvnw.cmd                       Windows Maven Wrapper
└── pom.xml                        Parent and module aggregation
```

## 🏁 Getting Started

### 📋 Prerequisites

- Git and an account with repository access.
- Docker Desktop in Linux container mode or Docker Engine with BuildKit and a Compose plugin supporting `--wait`. The first build needs internet access.
- PowerShell 7.5+ and Windows curl for the examples and verification scripts.
- JDK 21 for [host builds](#-testing--validation). Compose builds both services without a host JDK or Maven installation.

### ▶️ Configure and Start

```powershell
git clone https://github.com/yurijserrano/linkpulse.git
Set-Location linkpulse
```

In a fresh checkout, generate three distinct random passwords. Keep the private `.env` file for subsequent starts.

```powershell
if (Test-Path -LiteralPath .env) { throw 'Keep the existing .env and check its settings' }
Get-Content .env.example | ForEach-Object {
    if ($_ -match '_PASSWORD=$') {
        $_ + [Convert]::ToHexString([Security.Cryptography.RandomNumberGenerator]::GetBytes(24))
    } else { $_ }
} | Set-Content -Encoding utf8NoBOM .env
```

Alternatively, copy [.env.example](.env.example) to `.env` and fill in `LINK_DB_PASSWORD`, `ANALYTICS_DB_PASSWORD`, and `RABBITMQ_PASSWORD`. Never commit the file or share resolved configuration. Shell variables override file values. Editing the file alone does not rotate credentials in existing volumes.

If Windows reserves a port or another process uses it, change `GATEWAY_HTTP_PORT` or `RABBITMQ_MANAGEMENT_PORT` before starting. Leave `LINK_PUBLIC_BASE_URL` empty to derive the public URL from localhost and the gateway port. Adjust `$base` and Postman to match.

```powershell
docker compose config --quiet
docker compose up --build -d --wait --wait-timeout 120
docker compose ps
$base = 'http://localhost:8080'
curl.exe -fsS "$base/healthz"
```

Expect six healthy containers and `ok` from the Nginx listener. Keep this session open for the examples.

## 🌐 API Endpoints

| Method | Endpoint | Purpose | Success |
|---|---|---|---|
| POST | `/api/v1/links` | Create a link and return its metadata URL in `Location` | 201 Created |
| GET | `/api/v1/links/{code}` | Read `code`, `url`, `shortUrl`, and `createdAt` | 200 OK |
| HEAD | `/r/{code}` | Inspect the destination without publishing an event | 302 Found |
| GET | `/r/{code}` | Redirect and submit a best-effort event | 302 Found |
| GET | `/api/v1/analytics/{code}` | Read `code`, `totalRedirects`, and `lastRedirectAt` | 200 OK |

### 🔗 Follow a Short Link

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

Both redirects return an empty body, `Cache-Control: no-store`, and the exact destination in `Location`, including escapes, query, and fragment. Omitting `-L` keeps curl from visiting it.

Expect zero and null after HEAD on a fresh code. After GET, repeat **only the last query** after a short delay. On a healthy stack, expect one and a UTC timestamp. Another GET redirect can generate another event.

### 📄 Errors and Content Negotiation

Application errors use `application/problem+json` with `type`, `title`, `status`, `detail`, and `instance`. HEAD omits the body. Gateway errors can be HTML.

| Status | Example |
|---|---|
| 400 / 404 | Invalid destination or malformed analytics code → 400. Unknown or malformed code on a metadata lookup → 404. |
| 405 / 415 | Unsupported method or request media type. Send JSON with unique property names. |
| 406 | An unsupported response format can fail **after** a POST creates a link. Check `Location` before retrying. |
| 500 / 503 | Persistence failure or exhaustion of five code allocation attempts, respectively. |

## 📑 API Documentation — OpenAPI

Read the static OpenAPI 3.1 specifications for [Link Service](link-service/openapi.yaml) and [Analytics Service](analytics-service/openapi.yaml). Both describe the default gateway, response headers, schemas, and examples. See the [MVP HTTP contract](docs/MVP.md) for destination rules and error handling. The applications do not host Swagger UI.

## 📬 Postman Collection

1. In Postman, import the [LinkPulse Collection](postman/LinkPulse.postman_collection.json), then import the [Local Environment](postman/LinkPulse-Local.postman_environment.json).
2. Select **LinkPulse Local**. Keep `baseUrl` at `http://localhost:8080` or set the public gateway URL without a trailing slash. For port 9080, use `http://localhost:9080`.
3. Run **Link lifecycle** in order. **Create Short Link** clears the previous `code` and saves the new one for **Get Short Link** and subsequent requests. Keep `destination` unchanged during the run.
4. Send **HEAD Redirect** followed by **Check Analytics After HEAD** on the fresh link. Expect zero events. **Redirect to Original URL** uses GET and submits an event. Both requests disable automatic following so you can inspect the 302 and its headers.
5. Refresh **Get Link Analytics** to observe the asynchronous update. Run **Negative scenarios** independently for **Invalid URL**, **Link Not Found**, and **Invalid Analytics Code**.

The v0.1.0 demonstration passed 18 assertions across nine requests with **Postman Runtime 7.57.0**. The graphical import workflow was not tested.

## 🐳 Docker Infrastructure

[Docker Compose](compose.yaml) manages six containers, four networks, and three persistent named volumes. Only Nginx and RabbitMQ Management bind to host IPv4 loopback.

| Container | Networks | Persistent volume | Default host access |
|---|---|---|---|
| `nginx` | gateway | — | 127.0.0.1:8080 |
| `link-service` | gateway, messaging, links | — | Internal |
| `analytics-service` | gateway, messaging, analytics | — | Internal |
| `links-db` | links | links-data | Internal |
| `analytics-db` | analytics | analytics-data | Internal |
| `rabbitmq` | messaging | rabbit-data | 127.0.0.1:15672 (management) |

The **links** and **analytics** networks are internal. Each application connects only to its own database. All replicas of that application share the same data. The [Docker guide](docs/DOCKER.md) covers configuration, storage, and recovery.

## 🔀 Load Balancing & Horizontal Scaling

Compose can scale either service independently. [Nginx](nginx/nginx.conf) resolves replica addresses through Docker DNS and distributes HTTP requests by round robin. RabbitMQ separately assigns queued events to competing Analytics consumers.

Add a second replica of each application. `--no-deps` leaves dependencies alone and `--no-recreate` keeps the existing containers.

```powershell
docker compose up -d --no-deps --no-recreate --scale link-service=2 --scale analytics-service=2 --wait --wait-timeout 120 link-service analytics-service
docker compose ps
```

With `$base` and `$code` from the API example, repeat the reads below after discovery and compare `X-Request-Id` with upstream addresses in the gateway logs. Inspect queue consumers with the default virtual host.

```powershell
1..4 | ForEach-Object {
    curl.exe -sSi "$base/api/v1/links/$code"
    curl.exe -sSi "$base/api/v1/analytics/$code"
}
docker compose logs --tail 20 nginx
docker compose exec -T rabbitmq rabbitmqctl list_queues name consumers messages_ready messages_unacknowledged
```

The main queue `linkpulse.analytics.redirect.requests.v1` should have two consumers. You can also inspect it in [RabbitMQ Management](http://127.0.0.1:15672) using your configured broker account.

Return to one replica per application.

```powershell
docker compose up -d --no-deps --no-recreate --scale link-service=1 --scale analytics-service=1 --wait --wait-timeout 120 link-service analytics-service
docker compose ps
```

**Manual acceptance sample.** The stack went from six to eight containers and back to six without restarting Nginx. Both replicas of each service received HTTP requests. Two consumers recorded all eight redirects, four each in that run. See the [scaling guide](docs/SCALING.md) for transition behavior and verification.

## 🩺 Health Checks & Observability

`GET /healthz` checks Nginx. Docker also checks both databases, the AMQP listener, and application readiness. Inspect Actuator inside the containers. Nginx does not expose these endpoints.

```powershell
docker compose exec -T link-service curl -fsS http://127.0.0.1:8080/actuator/health/readiness
docker compose exec -T analytics-service curl -fsS http://127.0.0.1:8081/actuator/health/broker
```

| Internal path | What it checks |
|---|---|
| `/actuator/health/liveness` | Spring application liveness |
| `/actuator/health/readiness` | Application readiness and database connectivity |
| `/actuator/health/database` | Service-specific database |
| `/actuator/health/broker` | RabbitMQ connectivity |
| `/actuator/health` | Aggregate health, including RabbitMQ |

With RabbitMQ offline, readiness can stay up while broker and aggregate health are down. Application logs report failed publications and rejected deliveries. Only the [disposable test override](scripts/compose.metrics.yaml) exposes internal metrics for checking publications, registrations, retries, and duplicates.

### ⏹️ Shut Down the Stack

Keep the same project name and credentials when restarting. Normal shutdown removes containers and networks and retains all three named volumes. **Adding `-v` deletes their data.**

```powershell
docker compose down
```

## 🧪 Testing & Validation

### 🔨 Build Locally

Use JDK 21 with Docker running. From the repository root, choose installed Maven or the [Wrapper](.mvn/wrapper/maven-wrapper.properties), which pins the Maven distribution.

| Entry point | Full build |
|---|---|
| Installed Maven | `mvn clean verify` |
| Windows Wrapper | `.\mvnw.cmd clean verify` |
| Linux / macOS Wrapper | `./mvnw clean verify` |

To verify one service, insert `-f` and its POM path before `clean verify`. These Windows examples work with the Wrapper. You can also replace `.\mvnw.cmd` with `mvn` or use `./mvnw` on Linux or macOS.

```powershell
.\mvnw.cmd -f link-service/pom.xml clean verify
.\mvnw.cmd -f analytics-service/pom.xml clean verify
```

Run builds sequentially. JUnit and Spring integration tests cover HTTP contracts, persistence, concurrent writes, and messaging. Testcontainers starts real PostgreSQL and RabbitMQ instances.

After a full build, run these checks separately. The messaging script launches both JARs. Compose checks create disposable projects with their own ports, credentials, and volumes.

```powershell
pwsh -NoProfile -File scripts/verify-openapi.ps1
pwsh -NoProfile -File scripts/verify-messaging.ps1
pwsh -NoProfile -File scripts/verify-compose.ps1
pwsh -NoProfile -File scripts/verify-compose.ps1 -Scaling
```

### ✅ Verified v0.1.0 Baseline

| Validation | Result |
|---|---|
| Distinct automated tests | **129/129** across Link (78/78) and Analytics (51/51), counted once |
| Installed Maven and Windows Wrapper | 6/6 builds, zero failures, errors, or skips |
| Owner-operated manual acceptance | 14/14 scenarios on the accepted application baseline |
| Postman Runtime | 18/18 assertions |
| OpenAPI, packaged messaging, Compose, and horizontal scaling | All four checks passed |
| GitHub Actions | [Standard](https://github.com/yurijserrano/linkpulse/actions/runs/50687744933) and [extended](https://github.com/yurijserrano/linkpulse/actions/runs/50687798180) runs succeeded |

## ⚙️ Continuous Integration

[LinkPulse CI](.github/workflows/ci.yml) runs on pushes and pull requests targeting `main`. On Ubuntu, it validates both OpenAPI files, runs `./mvnw --batch-mode --no-transfer-progress clean verify`, checks executable JARs, and verifies Docker Compose.

Manual dispatch with **extended** enabled adds packaged messaging and scaling checks. See [current main runs](https://github.com/yurijserrano/linkpulse/actions/workflows/ci.yml?query=branch%3Amain) for changes since the release.

## ⚠️ Known Limitations

- **Local use.** The MVP targets trusted development and demonstrations. It has no authentication, authorization, or rate limiting and is unsuitable for production.
- **Delivery.** Bounded best-effort publication can lose events during failures, saturation, or shutdown. A timeout leaves delivery uncertain. Publisher confirms cannot guarantee end-to-end exactly-once delivery.
- **Counting.** Analytics is eventually consistent and may undercount. A valid code with zero events can be unknown, unused, or awaiting processing. Counts measure recorded requests regardless of whether clients reached the destination.
- **Recovery.** One broker provides no high availability. Dead letters have no automatic replay.
- **Scaling.** Adding or removing replicas can cause transient HTTP 502 or 504 responses. Consumers can receive unequal shares of work.

## 🚀 Future Improvements

- **Reliability.** Evaluate a transactional outbox for stronger publication guarantees, controlled DLQ replay, and safer replica transitions.
- **Operations.** Add production-grade observability and distributed tracing.
- **Security.** Harden deployment settings, add authentication, authorization, and rate limiting, and automate security and dependency scans.
- **Deployment.** Progress from Compose to a Docker Swarm deployment, then evaluate Kubernetes for multi-host orchestration.
- **Development.** Explore Postman CLI or Newman in CI and expand link management into a more complete URL-shortening platform.

## 👨‍💻 Author

**Yuri Serrano** · [@yurijserrano](https://github.com/yurijserrano)

## ⚖️ License

Copyright © 2026 Yuri Serrano.

This project is licensed under the GNU General Public License v3.0 only (GPL-3.0-only).

See the [LICENSE](LICENSE) file for the full license text.

Third-party dependencies remain under their respective licenses. See the Maven Wrapper [Apache license](licenses/Apache-2.0.txt) and [notice](licenses/Maven-Wrapper-NOTICE.txt).

**Redistribution.** The v0.1.0 release provides source code only. Locally built executable JARs include AspectJ Weaver 1.9.27 under EPL-2.0. Review compatibility and redistribution permissions before distributing combined binaries or container images.
