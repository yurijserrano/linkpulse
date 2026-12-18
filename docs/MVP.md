# LinkPulse MVP

LinkPulse is an original Java backend project for a Docker and Microservices
bootcamp. The goal is to create short links, resolve them quickly and measure
redirect requests while keeping analytics processing independent.

**Phase 1 scope:** establish two executable applications, their build and
context tests. All product behavior and deployment components below are planned.
The [architecture](ARCHITECTURE.md) describes ownership and failure modes.

## Planned HTTP contract

| Request | Expected success | Owner |
| --- | --- | --- |
| `POST /api/v1/links` | 201 Created with the generated code and short URL | Link |
| `GET /api/v1/links/{code}` | 200 OK with link details | Link |
| `GET /r/{code}` | 302 Found with the stored destination in `Location` | Link |
| `GET /api/v1/analytics/{code}` | 200 OK with the code and recorded redirect count | Analytics |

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
