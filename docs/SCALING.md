# Nginx and horizontal scaling

## Run on one host

Follow the [Docker setup](DOCKER.md) first. Start with one replica of each
service. Use the same project and settings for every command. The two
application services are the only scale targets.

```powershell
docker compose config --quiet
docker compose up --build -d --wait --wait-timeout 120
docker compose ps
docker compose up -d --no-deps --scale link-service=2 --scale analytics-service=2 --wait --wait-timeout 120 link-service analytics-service
docker compose ps
docker compose logs --tail 20 nginx
docker compose stats --no-stream
docker compose up -d --no-deps --scale link-service=1 --scale analytics-service=1 --wait --wait-timeout 120 link-service analytics-service
```

Use `docker compose down` when finished. Keep the three named volumes.
Do not combine the scale commands with fixed host ports for individual
replicas. The standard stack has no such mappings or fixed container names.

## Gateway contract

The host binds only IPv4 loopback. Use `http://localhost:8080` or change
`GATEWAY_HTTP_PORT` and leave `LINK_PUBLIC_BASE_URL` empty to derive the
public address. An explicit base takes precedence. Keep it consistent with
the public gateway. RabbitMQ Management remains a separate local tool.

| Path | Owner and typical methods |
| --- | --- |
| `/api/v1/links` | Link, POST |
| `/api/v1/links/{code}` | Link, GET |
| `/r/{code}` | Link, GET or HEAD |
| `/api/v1/analytics/{code}` | Analytics, GET |
| `/healthz` | Nginx itself, GET |

The [configuration](../nginx/nginx.conf) selects only those application
path shapes and delegates method and code validation to Spring. Other paths
including Actuator return 404. Nginx forwards the original request URI
including the query by using [proxy_pass without a URI](https://nginx.org/en/docs/http/ngx_http_proxy_module.html#proxy_pass).
It does not rewrite destinations or intercept upstream errors. Request
bodies, application Problem Details, status codes, Location and no-store
survive proxying. The gateway supplies a fixed upstream Host, clears
client-supplied forwarding authority and prefix headers, and sets protocol
and client address itself. Link builds URLs from configuration.

Nginx logs a generated request ID, method, status, upstream address and
upstream status. The response carries only the correlation ID in
`X-Request-Id`, with no internal addresses. The access log excludes
request URIs, headers, bodies and redirect targets. Critical-only error
logging limits diagnostic detail. Use container health and the routing
log together when investigating a failure.

## Discovery, balancing and failure behavior

The official [stable Nginx](https://nginx.org/en/download.html) Alpine
image is pinned to 1.30.9 and its manifest digest. It runs as UID/GID 101
with a read-only configuration mount. One worker is sufficient for this
local exercise. Nginx joins only the gateway network. The [open-source
upstream module](https://nginx.org/en/docs/http/ngx_http_upstream_module.html#resolve)
supports dynamic resolution since 1.27.3.

- Each upstream has a 64 KiB shared zone. The server names are
  `link-service:8080` and `analytics-service:8081`. Nginx refreshes IPv4
  addresses via [Docker DNS](https://docs.docker.com/engine/network/#dns-services)
  at 127.0.0.11 with two-second validity and a two-second resolver timeout.
  Static startup addresses would require updating or reloading the proxy.
- Default equal-weight round-robin suits stateless replicas with the same
  duties. No affinity or per-replica state is required. Least connections
  would add an active connection count to the choice without a demonstrated
  need for this workload. Exact equality is not a requirement.
- The gateway waits for initial Docker application health. Later DNS
  changes are independent of Docker health. Allow several seconds for
  convergence and additional time for JVM startup. An address can appear
  before readiness or persist after removal. The local Nginx health
  response proves only that its listener responds.
- A failed upstream can be passively excluded after one failure for three
  seconds when other peers exist. This depends on actual requests. There
  are no active upstream health checks. Connect timeout is two seconds,
  send and read inactivity timeouts are ten seconds each. The applications
  separately bound [database connection waits](ARCHITECTURE.md#database-timeouts).
  Neither layer guarantees a fixed end-to-end response time.
- `proxy_next_upstream off` avoids automatically repeating a POST or an
  event-producing GET. A caller may observe 502/504 during changes. A
  client retry can create another link or redirect event. HTTP requests
  have no exactly-once guarantee.

## Two independent distribution mechanisms

Nginx selects HTTP peers. RabbitMQ dispatches queued messages to competing
listeners independently. Each Analytics process uses one consumer with
prefetch four. Acknowledgement follows the database commit. All Analytics
instances share the event UUID constraint and query the same records.
Link instances share the links primary key and each has its own bounded
publisher with 64 waiting slots and a one-second budget. Adding instances
costs JVM memory, database connections and broker channels. The two databases
and broker remain shared resources. Saturation, failures and shutdown can
lose events as described in the [messaging design](ARCHITECTURE.md).

Compose supplies local replicas, DNS and persistent storage. Nginx handles
the HTTP entry point and RabbitMQ handles asynchronous distribution. These
cover the single-host MVP without the operations needed for Swarm or
Kubernetes. Replica counts are manual. The host, proxy, broker and each
database remain single points of failure. This setup provides neither
automatic scaling, multi-host scheduling nor multi-node high availability.

## Reproducible verification

Run both independent modes from the root with PowerShell 7.5 or newer.

```powershell
pwsh -NoProfile -File scripts/verify-compose.ps1
pwsh -NoProfile -File scripts/verify-compose.ps1 -Scaling
```

Both use unique disposable projects and targeted cleanup. The first
retains the [persistence and outage checks](DOCKER.md#verification-and-shutdown).
Both use a test-only Compose file to read Micrometer counters by
container-local curl. No new host ports or gateway paths are added.
The scaling test compares Nginx ID and start time, correlates requests with
the gateway-network addresses from Docker inspect and checks both peers
during discovery. After Compose reports healthy containers, read-only
probes sample both pools for at least five seconds and allow 45 seconds
for convergence. Transient gateway responses are printed. The script
does not send traffic continuously throughout the lifecycle transition.

The test exercises one shared code on both Link instances, creates eight
links concurrently, then sends three waves of eight redirects. It reconciles
per-instance submissions, confirmed routes and committed registrations with
broker publications, acknowledgements and public counts. It then injects
out-of-order events, duplicate IDs and one conflicting replay through the
real exchange. Both consumers must report duplicate handling. The script
returns to one replica per service and verifies another redirect. These
are functional checks, separate from the Maven suite and Phase 8 acceptance.

## Observed local run

With two replicas per service, both Link peers served four creates, eight
metadata reads and twelve redirects each in the concurrent workload. Each
Analytics peer served eight statistics queries. Including the initial
redirect and five separate shared-key checks, the publishers routed 16
and 14 events and consumers registered 16 and 14. The queue acknowledged
all 30. Seven later duplicate deliveries were handled across both JVMs.
These splits are observations, not expected ratios.

The same Nginx container and start time were observed before expansion,
at eight containers and after reduction to six. The post-change probe
windows completed in 5.3 and 5.1 seconds with no observed gateway errors.
These durations include the five-second minimum sampling window. They
do not measure the precise DNS convergence time or prove zero downtime.

A single Docker stats snapshot totaled about 1,385 MiB with eight containers
on a 7.625 GiB engine. Phase 5 observed about 795 MiB with five containers
under a different light workload. Neither snapshot is a performance
benchmark or a capacity estimate.
