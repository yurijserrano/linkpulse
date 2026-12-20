# Changelog

LinkPulse follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/)
and [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [0.1.0] - 2026-12-20

### Added

- Create and retrieve short links, inspect destinations with HEAD and
  redirect with HTTP 302 on GET.
- Read asynchronous redirect counts and the latest recorded occurrence.
  Each Spring Boot service owns a PostgreSQL database and Flyway migrations.
- Publish redirect requests through RabbitMQ with bounded best effort.
  Consumers deduplicate by event ID, retry transient failures and route
  rejected deliveries to a dead-letter queue.
- Run locally with Docker Compose, persistent volumes, health checks and
  an Nginx gateway that balances HTTP requests across application replicas.
- Explore both OpenAPI contracts and run the Postman collection locally.
- Verify the applications with Maven, Testcontainers, infrastructure
  scripts and standard or extended GitHub Actions checks.

[0.1.0]: https://github.com/yurijserrano/linkpulse/releases/tag/v0.1.0
