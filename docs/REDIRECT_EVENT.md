# Redirect request v1

The [canonical JSON fixture](redirect.requested.v1.json) is read by both
modules' independent contract tests. The direct routing key
`redirect.requested.v1` is the sole version selector. There is no Java type
header or redundant schema version. A valid GET resolved by Link represents
one redirect request, regardless of what happens at the destination.

The body is a single UTF-8 JSON object of at most 4096 bytes with media
type `application/json`. All four properties are required JSON strings.

| Field | Contract |
| --- | --- |
| eventId | Canonical hyphenated UUID generated once by Link, unchanged for any replay. |
| code | Exactly eight ASCII letters or digits, case-sensitive. |
| eventType | Literal `REDIRECT_REQUESTED`. |
| occurredAt | Original UTC instant at redirect resolution, ISO 8601 with uppercase T and Z, four-digit year 0001–9999 and up to six fractional digits to match PostgreSQL precision. |

Duplicate keys, trailing documents, invalid values, missing or non-string
fields and malformed JSON are rejected. Additional fields are ignored for
additive compatibility within the size limit. Breaking changes require
a new routing key and a compatible consumer before producer rollout.
Unbound versions are returned to mandatory publishers. Unsupported keys
delivered to the v1 queue and malformed bodies are permanent failures
and go to the dead-letter queue. Preserve the original UUID and occurrence
time when replaying. IDs deduplicate across redeliveries. Conflicting
payloads for a committed ID cannot overwrite it.
