#Requires -Version 7.5
# Run with pwsh -NoProfile -File scripts/verify-compose.ps1 from the repository root.
param([switch]$Scaling)

$files = @('-f','compose.yaml')
if ($Scaling) { $files += '-f','scripts/compose.metrics.yaml' }

$ErrorActionPreference = 'Stop'
$project = 'linkpulse-check-' + [guid]::NewGuid().ToString('N').Substring(0, 12)
$label = "com.docker.compose.project=$project"
$volumes = 'links-data', 'analytics-data', 'rabbit-data'
$destination = 'https://example.org/a%2Fb?q=x%20y#part'
$queue = 'linkpulse.analytics.redirect.requests.v1'
$handler = [Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$client = [Net.Http.HttpClient]::new($handler)
$client.Timeout = [TimeSpan]::FromSeconds(5)

function Invoke-Docker {
    docker @args
    if ($LASTEXITCODE) { throw "Docker command failed: $($args[0])" }
}

function Invoke-Stack {
    Invoke-Docker compose --progress quiet --project-name $project --env-file .env.example @files @args
}

function Wait-Condition([string]$Description, [scriptblock]$Check, [int]$Seconds = 60) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (& $Check) { return }
        Start-Sleep -Milliseconds 500
    } while ($watch.Elapsed.TotalSeconds -lt $Seconds)
    throw "Deadline exceeded: $Description"
}

function Get-Health([string]$Service, [string]$Group = '') {
    $port = if ($Service -eq 'link-service') { 8080 } else { 8081 }
    $body = Invoke-Stack exec -T $Service curl -sS --max-time 6 "http://127.0.0.1:$port/actuator/health$Group"
    return ($body | ConvertFrom-Json).status
}

function Assert-Health([string]$Service, [string]$Broker) {
    # Each application reconnects independently of the broker's own health check.
    Wait-Condition "$Service broker health $Broker" {
        (Get-Health $Service '/broker') -eq $Broker
    }
    foreach ($group in '/liveness', '/readiness', '/database', '/broker', '') {
        $expected = if ($group -in '/broker','') { $Broker } else { 'UP' }
        if ((Get-Health $Service $group) -ne $expected) { throw "Expected $Service health$group $expected" }
    }
}

function Wait-Queue([int]$Ready, [int]$Consumers) {
    Wait-Condition "queue ready=$Ready consumers=$Consumers" {
        $q = Invoke-RestMethod "$management/api/queues/%2F/$queue" -Headers $auth -TimeoutSec 5
        $q.durable -and $q.messages_ready -eq $Ready -and $q.consumers -eq $Consumers -and
            $q.messages_unacknowledged -eq 0
    }
    Write-Host "Durable queue ready=$Ready consumers=$Consumers unacknowledged=0"
}

function Wait-Gateway {
    Wait-Condition 'gateway routing to both services' {
        foreach ($path in 'api/v1/links/Unknown1','api/v1/analytics/Unknown1') {
            $response = Invoke-WebRequest "$gateway/$path" -TimeoutSec 5 -SkipHttpErrorCheck
            if ($response.StatusCode -in 502,503,504) {
                Write-Host "Transient HTTP $($response.StatusCode) for $path"
                return $false
            }
            if ($path.Contains('/analytics/')) { return $response.StatusCode -eq 200 }
            if ($response.StatusCode -ne 404 -or $response.Headers['Content-Type'] -notlike 'application/problem+json*') {
                throw 'Unexpected Link response'
            }
        }
    }
}

function Assert-Redirect {
    $response = $client.GetAsync("$gateway/r/$code").GetAwaiter().GetResult()
    try {
        if ([int]$response.StatusCode -ne 302 -or $response.Headers.Location.OriginalString -cne $destination) {
            throw 'Unexpected redirect'
        }
    } finally {
        $response.Dispose()
    }
}

function Assert-Metadata {
    $data = Invoke-RestMethod "$gateway/api/v1/links/$code" -TimeoutSec 5
    if ($data.code -cne $code -or $data.url -cne $destination -or $data.shortUrl -cne "$gateway/r/$code" -or
        $data.createdAt -ne $created.createdAt) { throw 'Link metadata changed' }
}

function Wait-Statistics([int]$Total) {
    Wait-Condition "totalRedirects=$Total" {
        $stats = Invoke-RestMethod "$gateway/api/v1/analytics/$code" -TimeoutSec 5
        if ($stats.totalRedirects -gt $Total) { throw 'Unexpected overcount' }
        $stats.code -ceq $code -and $stats.totalRedirects -eq $Total -and
            (($null -eq $stats.lastRedirectAt) -eq ($Total -eq 0))
    }
    Write-Host "$code totalRedirects=$Total"
}

function Assert-Container($item) {
    $networks = @{
        'nginx' = 'gateway'
        'link-service' = 'links','messaging','gateway'
        'analytics-service' = 'analytics','messaging','gateway'
        'links-db' = 'links'
        'analytics-db' = 'analytics'
        'rabbitmq' = 'messaging'
    }
    $mounts = @{
        'links-db' = 'links-data:/var/lib/postgresql/data'
        'analytics-db' = 'analytics-data:/var/lib/postgresql/data'
        'rabbitmq' = 'rabbit-data:/var/lib/rabbitmq'
    }
    $service = $item.Config.Labels.'com.docker.compose.service'
    $actual = $item.NetworkSettings.Networks.PSObject.Properties.Name
    $expected = $networks[$service] | ForEach-Object { "${project}_$_" }
    if ($item.State.Health.Status -ne 'healthy' -or (Compare-Object @($expected) @($actual))) {
        throw "Unexpected health or networks for $service"
    }
    $bindings = $item.HostConfig.PortBindings.PSObject.Properties
    $ports = @($bindings | ForEach-Object { $_.Name })
    $allowed = @{ nginx = '8080/tcp'; rabbitmq = '15672/tcp' }
    if ($allowed.ContainsKey($service)) {
        if ($ports.Count -ne 1 -or $ports[0] -ne $allowed[$service] -or
            $item.HostConfig.PortBindings.($ports[0])[0].HostIp -ne '127.0.0.1') {
            throw "Unexpected published ports for $service"
        }
    } elseif ($ports.Count) { throw "Unexpected published port on $service" }
    if ($mounts.ContainsKey($service)) {
        $mount = $item.Mounts
        if ($mount.Count -ne 1 -or $mount[0].Type -ne 'volume' -or
            "$($mount[0].Name):$($mount[0].Destination)" -cne "${project}_$($mounts[$service])") {
            throw "Unexpected mount for $service"
        }
    } elseif ($service -eq 'nginx') {
        $config = @($item.Mounts | Where-Object Destination -eq '/etc/nginx/nginx.conf')
        if ($config.Count -ne 1 -or $config[0].RW -or $item.Config.User -ne '101:101') {
            throw 'Unexpected Nginx user or configuration mount'
        }
    } elseif ($item.Config.User -ne '10001:10001') { throw "Unexpected user for $service" }
}

function Get-Inventory {
    $ids = @(Invoke-Stack ps -q)
    if ($ids.Count -ne 6) { throw 'Expected six containers' }
    $inventory = @{}
    foreach ($item in (Invoke-Docker inspect @ids | ConvertFrom-Json)) {
        Assert-Container $item
        $service = $item.Config.Labels.'com.docker.compose.service'
        $actual = $item.NetworkSettings.Networks.PSObject.Properties.Name
        $inventory[$service] = $item.Id
        Write-Host "$service healthy networks=$actual"
    }
    return $inventory
}

function Get-LocalPort {
    $listener = [Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback, 0)
    $listener.Start()
    try { return $listener.LocalEndpoint.Port } finally { $listener.Stop() }
}

function Remove-TestStack {
    Invoke-Stack down --rmi local
    foreach ($name in $volumes) {
        $volume = "${project}_$name"
        $owned = Invoke-Docker volume ls -q --filter "label=$label" --filter "label=com.docker.compose.volume=$name"
        if ($owned -ceq $volume) { Invoke-Docker volume rm $volume | Out-Null }
    }
    if ((Invoke-Docker ps -aq --filter "label=$label") -or
        (Invoke-Docker network ls -q --filter "label=$label") -or
        (Invoke-Docker volume ls -q --filter "label=$label")) {
        throw "Check remaining resources for $project"
    }
    Write-Host "Removed isolated project $project"
}

$settings = @{
    LINK_DB_NAME = 'links'
    ANALYTICS_DB_NAME = 'analytics'
    LINK_DB_USERNAME = 'link_test'
    ANALYTICS_DB_USERNAME = 'analytics_test'
    LINK_DB_PASSWORD = [guid]::NewGuid().ToString('N')
    ANALYTICS_DB_PASSWORD = [guid]::NewGuid().ToString('N')
    RABBITMQ_PASSWORD = [guid]::NewGuid().ToString('N')
    RABBITMQ_USERNAME = 'pulse_test'
    RABBITMQ_VHOST = '/'
    LINK_PUBLIC_BASE_URL = ''
}
$previous = @{}
$cleanup = $false
try {
    Write-Host "Testing $project"
    Invoke-Docker info --format '{{.ServerVersion}}'
    if ((Invoke-Docker ps -aq --filter "label=$label") -or
        (Invoke-Docker network ls -q --filter "name=$project") -or
        (Invoke-Docker volume ls -q --filter "name=$project") -or
        (Invoke-Docker image ls -q --filter "reference=$project-*")) {
        throw 'Project name already in use'
    }
    $ports = @()
    foreach ($key in 'GATEWAY_HTTP_PORT','RABBITMQ_MANAGEMENT_PORT') {
        do { $port = Get-LocalPort } while ($port -in $ports)
        $ports += $port
        $settings[$key] = "$port"
    }
    foreach ($key in $settings.Keys) {
        $previous[$key] = [Environment]::GetEnvironmentVariable($key)
        [Environment]::SetEnvironmentVariable($key, $settings[$key])
    }
    $gateway = "http://localhost:$env:GATEWAY_HTTP_PORT"
    $management = "http://127.0.0.1:$env:RABBITMQ_MANAGEMENT_PORT"
    $token = [Text.Encoding]::UTF8.GetBytes("$($env:RABBITMQ_USERNAME):$env:RABBITMQ_PASSWORD")
    $auth = @{ Authorization = 'Basic ' + [Convert]::ToBase64String($token) }

    Invoke-Stack config --quiet
    $cleanup = $true
    Invoke-Stack up --build -d --wait --wait-timeout 120
    $initial = Get-Inventory
    Wait-Gateway
    foreach ($service in 'link-service','analytics-service') {
        if (!((Invoke-Stack logs $service) -match 'Successfully applied 1 migration')) {
            throw "Missing Flyway V1 for $service"
        }
    }
    if ($Scaling) {
        . "$PSScriptRoot/scaling-checks.ps1"
        return
    }
    Assert-Health link-service UP
    Assert-Health analytics-service UP
    $created = Invoke-RestMethod "$gateway/api/v1/links" -Method Post -ContentType application/json `
        -Body (@{url=$destination} | ConvertTo-Json) -TimeoutSec 5 -StatusCodeVariable status
    $code = $created.code
    if ($status -ne 201 -or $code -cnotmatch '^[a-zA-Z0-9]{8}$') { throw 'Unexpected link creation' }
    Assert-Metadata
    Wait-Statistics 0
    Assert-Redirect
    Wait-Statistics 1
    Wait-Queue 0 1
    Invoke-Docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.CPUPerc}}' @($initial.Values)

    Invoke-Stack up -d --no-deps --force-recreate --wait --wait-timeout 90 link-service analytics-service
    $replaced = Get-Inventory
    Wait-Gateway
    foreach ($name in $initial.Keys) {
        if (($initial[$name] -ne $replaced[$name]) -ne $name.EndsWith('-service')) {
            throw "Unexpected recreation for $name"
        }
    }
    Assert-Metadata
    Wait-Statistics 1
    Invoke-Stack stop analytics-service
    Wait-Queue 0 0
    1..3 | ForEach-Object { Assert-Redirect }
    Wait-Queue 3 0

    # Preserve the queue while replacing the broker and keeping Analytics offline.
    Invoke-Stack stop rabbitmq
    Assert-Health link-service DOWN
    Assert-Metadata
    Invoke-Stack up -d --no-deps --force-recreate --wait --wait-timeout 90 rabbitmq
    if ((Invoke-Stack ps -q rabbitmq) -eq $replaced.rabbitmq) { throw 'Broker container unchanged' }
    Wait-Queue 3 0
    Invoke-Stack up -d --no-deps --wait --wait-timeout 90 analytics-service
    Wait-Gateway
    Wait-Statistics 4
    Wait-Queue 0 1

    Invoke-Stack stop rabbitmq
    Assert-Health link-service DOWN
    Assert-Health analytics-service DOWN
    Wait-Statistics 4
    Assert-Redirect
    Write-Host 'Broker offline: HTTP ready, aggregate health DOWN, redirect and statistics available'
    Invoke-Stack up -d --wait --wait-timeout 90 rabbitmq
    Wait-Queue 0 1
    Assert-Health link-service UP
    Assert-Health analytics-service UP
    Wait-Statistics 4
    Assert-Redirect
    Wait-Statistics 5
    Wait-Queue 0 1

    Invoke-Stack stop analytics-db
    if ((Get-Health analytics-service '/readiness') -ne 'DOWN' -or (Get-Health analytics-service '/database') -ne 'DOWN' -or
        (Get-Health analytics-service '/liveness') -ne 'UP' -or (Get-Health analytics-service '/broker') -ne 'UP') {
        throw 'Unexpected database failure health'
    }
    Assert-Health link-service UP
    Write-Host 'Analytics database offline: Analytics unready but live, Link unaffected'
    $beforeShutdown = Invoke-Stack ps -aq
    Invoke-Stack down
    if (@(Invoke-Docker volume ls -q --filter "label=$label").Count -ne 3) { throw 'Volumes missing' }
    Invoke-Stack up -d --wait --wait-timeout 120
    $restored = Get-Inventory
    Wait-Gateway
    foreach ($name in $initial.Keys) {
        if ($restored[$name] -in $beforeShutdown) {
            throw "Expected a new $name container"
        }
    }
    Assert-Metadata
    Wait-Statistics 5
    Wait-Queue 0 1
    Assert-Health link-service UP
    Assert-Health analytics-service UP
} finally {
    $client.Dispose()
    try {
        if ($cleanup) { Remove-TestStack }
    } finally {
        foreach ($key in $previous.Keys) { [Environment]::SetEnvironmentVariable($key, $previous[$key]) }
    }
}
Write-Host 'PASS: Compose HTTP, messaging, isolation, recovery and persistence'
