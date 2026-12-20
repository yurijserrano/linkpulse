#Requires -Version 7.5
# Mount only the public contracts and lint rules. No project credentials or network.
$ErrorActionPreference = 'Stop'
$image = 'redocly/cli:2.97.0@sha256:d224c3306b0d77d6e5ad904508a2218c3bf968fb9690a43d9946bd27a30efd1c'
$root = Split-Path $PSScriptRoot
docker run --rm --network none -e REDOCLY_TELEMETRY=off -w /specs `
    --mount "type=bind,source=${PSScriptRoot}/redocly.yaml,target=/specs/redocly.yaml,readonly" `
    --mount "type=bind,source=${root}/link-service/openapi.yaml,target=/specs/link.yaml,readonly" `
    --mount "type=bind,source=${root}/analytics-service/openapi.yaml,target=/specs/analytics.yaml,readonly" `
    $image lint link.yaml analytics.yaml
if ($LASTEXITCODE) { throw 'OpenAPI verification failed' }
