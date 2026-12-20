# LinkPulse MVP

LinkPulse is an original Java backend project for a Docker and Microservices
bootcamp. The goal is to create short links, resolve them quickly and measure
redirect requests while keeping analytics processing independent.

LinkPulse exposes both APIs through one local Nginx gateway in the
[Compose environment](DOCKER.md). Link
submits [redirect events](REDIRECT_EVENT.md) asynchronously. Analytics
records them in its own PostgreSQL database and serves statistics.
The [architecture](ARCHITECTURE.md) describes ownership and failure modes.

## MVP HTTP contract

Use `http://localhost:8080` by default. [Gateway and scaling](SCALING.md)
explains DNS refresh, replica changes and how to verify distribution.
The gateway keeps application health and metrics endpoints private.

The [Link](../link-service/openapi.yaml) and
[Analytics](../analytics-service/openapi.yaml) OpenAPI 3.1 contracts
describe each service through the default gateway. Run
`pwsh -NoProfile -File scripts/verify-openapi.ps1` with PowerShell 7.5+
and Docker to lint both files. The pinned Redocly CLI container reads only
the contracts and rules, with networking disabled after the image pull.
It checks structure, references, operations and examples. Compare changes
with the MVC tests and both [gateway checks](SCALING.md#reproducible-verification).

| Request | Expected success | Owner |
| --- | --- | --- |
| `POST /api/v1/links` | 201 Created with the generated code and short URL | Link |
| `GET /api/v1/links/{code}` | 200 OK with link details | Link |
| `GET /r/{code}` | 302 Found with the stored destination in `Location` | Link |
| `HEAD /r/{code}` | 302 Found with the same headers and no event | Link |
| `GET /api/v1/analytics/{code}` | 200 OK with the code, recorded count and latest occurrence | Analytics |

- Accept valid absolute HTTP and HTTPS URLs with a host. Reject missing,
  malformed, relative or unsupported destinations with 400 Bad Request.
- Generate unique codes and persist links across application restarts.
  Unknown codes return 404 Not Found on both Link read routes.
- Count valid redirect requests processed by Link. A 302 cannot establish
  whether the client followed the redirect or reached the destination.
  Failed lookups produce no redirect events.
- Return 200 with a zero count for any well-formed code with no events.
  Analytics cannot distinguish a new link from an unknown code, delayed
  processing or lost events. It reads only its own data.

## Link metadata

Send JSON to `POST /api/v1/links`, for example `{"url":"https://github.com"}`.
Clients must use unique property names and send one unambiguous `url`.
The current REST reader ignores unknown properties and has been observed
to keep the last repeated `url`. Do not rely on this duplicate handling.
Strict rejection is deferred. The [event format](REDIRECT_EVENT.md)
already rejects duplicate keys independently of the REST reader.

Each successful request creates an independent link, even for a repeated
destination. The 201 response identifies the metadata resource in
`Location`, for example `http://localhost:8080/api/v1/links/a8F2kP7z`.
The response body and the subsequent GET representation have this shape:

```json
{
  "code": "a8F2kP7z",
  "url": "https://github.com",
  "shortUrl": "http://localhost:8080/r/a8F2kP7z",
  "createdAt": "2026-12-18T14:30:00Z"
}
```

Configure `LINK_PUBLIC_BASE_URL` with the externally visible HTTP(S) base,
including any proxy prefix and excluding queries and fragments. It defaults
to `http://localhost:8080`. Set it separately when changing ports. Neither
Host nor forwarding headers determine the returned URLs.

Both Link read routes require exactly eight case-sensitive ASCII letters
or digits. Malformed codes and matrix suffixes (literal or encoded)
return 404. Query parameters do not change the code.

## Redirects

`GET /r/a8F2kP7z` returns 302 Found with the original URL in `Location`,
an empty body and `Cache-Control: no-store`. The service never fetches the
destination. Unknown codes, invalid code segments and matrix parameters
on the redirect path return 404. Only successfully resolved GET requests
submit events. HEAD returns the same redirect headers without submitting
an event. Creating links and reading metadata also produce no events.

The request thread waits for neither broker confirmation nor Analytics.
Statistics can change before or after the client sees the 302.

- With Analytics stopped, RabbitMQ can retain routed events until a
  consumer returns and processes them.
- With Analytics running but its database down, the consumer keeps working.
  After at most three attempts it rejects an exhausted delivery without
  requeue. In the tested topology it reaches the dead-letter queue (DLQ).
  Restoring PostgreSQL does not replay it. The count can stay below the
  number of successful redirects.
- With RabbitMQ unavailable, Link can still redirect using its database.
  New events may never reach the broker. Reconnection enables new sends
  without reconstructing missed events.

## Analytics

`GET /api/v1/analytics/a8F2kP7z` returns HTTP 200 with JSON. For example,
two distinct registered requests with the latest occurrence at 13:30 UTC
produce:

```json
{
  "code": "a8F2kP7z",
  "totalRedirects": 2,
  "lastRedirectAt": "2026-12-18T13:30:00Z"
}
```

The count is an integer. The time is an ISO 8601 UTC instant. Replaying an
ID cannot change either field. For a valid code without events, including
a code differing only in case, the result is HTTP 200 with an explicit null:

```json
{
  "code": "A8F2kP7z",
  "totalRedirects": 0,
  "lastRedirectAt": null
}
```

Codes must contain exactly eight ASCII letters or digits. Malformed code
segments return 400. Persistence errors return 500 with a generic detail.
Both use the application error format below. Analytics has no public
event submission route. POST to the statistics resource returns 405.

## Destination policy

The MVP accepts up to 2,048 ASCII characters, a product limit that keeps
storage and redirect headers bounded. Send international names as Punycode
and encode non-ASCII path, query and fragment data with percent escapes.
Use an absolute HTTP(S) URI with a syntactically valid host, DNS labels up
to 63 characters and name up to 253 characters excluding a trailing dot.
IPv4 and bracketed IPv6 literals are supported. Scoped IPv6, credentials,
whitespace and empty ports are rejected. Explicit ports must be 1–65535.
No trimming, rewriting, DNS resolution or destination requests occur.
Syntax checks cannot establish that a destination is safe or reachable.
Clients can interpret a numeric host such as `2130706433` as a loopback
address. LinkPulse preserves the supplied text without resolving it.

## Application errors

For the errors described here both services use RFC 9457
`application/problem+json`. LinkPulse explicitly includes `type`,
`title`, `status`, `detail` and `instance` as a project convention.
The type is `about:blank`. Unsupported methods on mapped application
resources return 405 with `Allow`. A POST to the Link creation endpoint
with an unsupported media type returns 415 with `Accept`.
An unsupported response format such as `Accept: application/xml` on a
JSON operation returns 406 with the same five problem fields and an
`Accept` header listing supported media types. Negotiation can fail after
creation. Check the metadata `Location` before repeating a POST because
another attempt can create a second link.
The [gateway's own responses](SCALING.md#gateway-errors) can use HTML.

For Link requests, the following rules also apply.
Missing input, malformed JSON and invalid destinations return 400.
Unknown codes return 404. Five consecutive code conflicts return 503.
An unexpected persistence failure returns 500 with a generic detail.
Responses omit rejected values, database diagnostics and stack traces.

## MVP acceptance checklist

- [x] Automated tests and manual HTTP checks demonstrate all success and error
      cases above, including the exact redirect status and header.
- [x] Each service owns its PostgreSQL data. Restarting a service preserves
      its records. Neither service reads the other's database.
- [x] A new redirect eventually increments the count under normal conditions.
      Concurrent replay of the same event ID increments it only once.
- [x] With the consumer stopped, valid redirects still work and queued events
      are processed after recovery. Redirects continue during a broker outage
      and new events reach Analytics after reconnection.
- [x] Docker Compose starts the stack on one host. The databases and queued
      messages survive controlled recreation with the same named volumes.
- [x] Scale each application to two replicas and verify Nginx routes requests
      after scale changes. Verify competing consumers share queue work.
- [x] Both services document their APIs with OpenAPI. GitHub Actions runs
      automated verification. Reproduce the stack from documented steps and
      record manual acceptance before release.

## Limits and later work

The MVP targets local demonstration. Public production deployment,
authentication and rate limiting are excluded. Counts may lag or undercount
during failures. The design provides neither guaranteed event delivery nor
host failover. A transactional outbox, access controls, traffic limits and
multi-host deployment with Docker Swarm, Kubernetes or AWS are future options.
