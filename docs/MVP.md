# LinkPulse MVP

LinkPulse is an original Java backend project for a Docker and Microservices
bootcamp. The goal is to create short links, resolve them quickly and measure
redirect requests while keeping analytics processing independent.

**Phase 3:** Link supports creation, retrieval and redirects. Analytics
records events internally and serves statistics from its own PostgreSQL
database. Real redirects do not populate Analytics yet. Message delivery
is planned for Phase 4.
The [architecture](ARCHITECTURE.md) describes ownership and failure modes.

## MVP HTTP contract

| Request | Expected success | Owner |
| --- | --- | --- |
| `POST /api/v1/links` | 201 Created with the generated code and short URL | Link |
| `GET /api/v1/links/{code}` | 200 OK with link details | Link |
| `GET /r/{code}` | 302 Found with the stored destination in `Location` | Link |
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

## Redirects

`GET /r/a8F2kP7z` returns 302 Found with the original URL in `Location`,
an empty body and `Cache-Control: no-store`. The service never fetches the
destination. An unknown code returns 404 without a redirect. Publishing
redirect events belongs to Phase 4.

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
Both use RFC 9457 `application/problem+json` with `type`, `title`, `status`,
`detail` and `instance`. Analytics has no public event submission route.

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

## Link errors

Link endpoints use RFC 9457 `application/problem+json` with `type`,
`title`, `status`, `detail` and `instance`. The type is `about:blank`.
Missing input, malformed JSON and invalid destinations return 400.
Unknown codes return 404. Five consecutive code conflicts return 503.
An unexpected persistence failure returns 500 with a generic detail.
Responses omit rejected values, database diagnostics and stack traces.

## MVP acceptance checklist

- [ ] Automated tests and manual HTTP checks demonstrate all success and error
      cases above, including the exact redirect status and header.
- [ ] Each service owns its PostgreSQL data. Restarting a service preserves
      its records. Neither service reads the other's database.
- [ ] A new redirect eventually increments the count under normal conditions.
      Concurrent replay of the same event ID increments it only once.
- [ ] With consumers stopped, valid redirects still work and queued events
      are processed after recovery. With the broker down, redirects complete
      within the documented publication budget plus normal lookup and HTTP time.
- [ ] Docker Compose starts the stack on one host. Scale each application to
      multiple replicas and verify Nginx distributes requests to live replicas
      after scale changes. Verify competing consumers share queue work.
- [ ] Both services document their APIs with OpenAPI. GitHub Actions runs
      automated verification. Reproduce the stack from documented steps and
      record manual acceptance before release.

## Limits and later work

The MVP targets local demonstration. Public production deployment,
authentication and rate limiting are excluded. Counts may lag or undercount
during failures. The design provides neither guaranteed event delivery nor
host failover. A transactional outbox, access controls, traffic limits and
multi-host deployment with Docker Swarm, Kubernetes or AWS are future options.
