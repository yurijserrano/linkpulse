#Requires -Version 7.5
# Run from the repository root after clean verify. Only temporary containers are used.
$ErrorActionPreference = 'Stop'
$run = "linkpulse-phase4-" + [guid]::NewGuid().ToString("N").Substring(0, 12)
$containers = [System.Collections.Generic.List[string]]::new()
$apps = [System.Collections.Generic.List[System.Diagnostics.Process]]::new()
$queue = 'linkpulse.analytics.redirect.requests.v1'
$key = 'redirect.requested.v1'
$destination = 'https://example.org/a%2Fb?q=x%20y#part'
$handler = [System.Net.Http.HttpClientHandler]::new()
$handler.AllowAutoRedirect = $false
$client = [System.Net.Http.HttpClient]::new($handler)
$client.Timeout = [TimeSpan]::FromSeconds(5)

function Wait-Condition([string]$Description, [scriptblock]$Check, [int]$Seconds = 45) {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    do {
        if (& $Check) { return }
        Start-Sleep -Milliseconds 250
    } while ($watch.Elapsed.TotalSeconds -lt $Seconds)
    throw "Deadline exceeded: $Description"
}

function Start-FixtureContainer([string]$Name, [string[]]$Options) {
    $id = docker run --rm -d --label "linkpulse.run=$run" --name "$run-$Name" @Options
    if ($LASTEXITCODE -or $id -notmatch '^[0-9a-f]{64}$') { throw "Container failed: $Name" }
    $containers.Add($id)
    return $id
}

function Get-LocalPort([string]$Id, [int]$Port) {
    $mapping = docker port $Id "$Port/tcp"
    if ($LASTEXITCODE -or $mapping -notmatch '^127\.0\.0\.1:(\d+)$') { throw 'Unexpected port mapping' }
    return $Matches[1]
}

function Start-FixtureService([string]$Name, [string]$Database, [string]$Password) {
    $target = "$Name-service/target"
    $log = "$target/$run.log"
    $prefix = $Name.ToUpperInvariant()
    $settings = @{
        RABBITMQ_HOST = '127.0.0.1'
        RABBITMQ_PORT = $amqpPort
        RABBITMQ_USERNAME = 'pulse'
        RABBITMQ_PASSWORD = $brokerPassword
        RABBITMQ_VHOST = '/'
        "${prefix}_DB_URL" = "jdbc:postgresql://127.0.0.1:$(Get-LocalPort $Database 5432)/$Name"
        "${prefix}_DB_USERNAME" = $Name
        "${prefix}_DB_PASSWORD" = $Password
        "${prefix}_SERVICE_PORT" = '0'
    }
    $java = Join-Path $env:JAVA_HOME 'bin/java'
    $options = @{}
    if ($IsWindows) {
        $java += '.exe'
        $options.WindowStyle = 'Hidden'
    }
    $process = Start-Process -FilePath $java @options -PassThru `
        -ArgumentList @('-jar', "$target/$Name-service-0.1.0-SNAPSHOT.jar", '--server.address=127.0.0.1') `
        -Environment $settings -RedirectStandardOutput $log -RedirectStandardError "$target/$run.err"
    $apps.Add($process)
    Wait-Condition "$Name startup" {
        if ($process.HasExited) { throw "Startup failed. Check $log" }
        Select-String -Path $log -Pattern 'Started .*ServiceApplication in' -Quiet
    }
    $match = Select-String -Path $log -Pattern 'Tomcat started on port (\d+) '
    $base = "http://127.0.0.1:$($match.Matches[0].Groups[1].Value)"
    Wait-Condition "$Name health" {
        (Invoke-RestMethod "$base/actuator/health" -SkipHttpErrorCheck -TimeoutSec 5).status -eq 'UP'
    }
    Write-Host "$Name PID $($process.Id) health UP"
    return $base
}

function Invoke-BrokerApi([string]$Path, [string]$Method = 'GET', $Body = $null) {
    $options = @{ Headers = $auth; Method = $Method; TimeoutSec = 5 }
    if ($null -ne $Body) {
        $options.ContentType = 'application/json'
        $options.Body = ConvertTo-Json $Body -Depth 8 -Compress
    }
    Invoke-RestMethod "$management/api/$Path" @options
}

function Invoke-RedirectCheck([string]$Path, [int]$Expected = 302, [string]$Method = 'GET') {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), "$link$Path")
    $response = $client.Send($request)
    try {
        if ([int]$response.StatusCode -ne $Expected) { throw "Unexpected status for $Method $Path" }
        if ($Expected -eq 302 -and $response.Headers.Location.OriginalString -cne $destination) {
            throw 'Redirect target changed'
        }
    } finally {
        $response.Dispose()
        $request.Dispose()
    }
}

function New-FixtureLink {
    $created = Invoke-RestMethod "$link/api/v1/links" -Method Post -ContentType 'application/json' `
        -Body (@{url=$destination} | ConvertTo-Json) -StatusCodeVariable status -TimeoutSec 5
    if ($status -ne 201) { throw 'Expected HTTP 201' }
    return $created.code
}

function Wait-Statistics([string]$Code, [int]$Total, [string]$Last) {
    Wait-Condition "$Code expected total $Total" {
        $raw = Invoke-WebRequest "$analytics/api/v1/analytics/$Code" -TimeoutSec 5
        $value = ConvertFrom-Json $raw.Content -DateKind String
        if ($value.totalRedirects -gt $Total) { throw "Overcount for $Code" }
        $value.code -ceq $Code -and $value.totalRedirects -eq $Total -and [string]$value.lastRedirectAt -ceq $Last
    }
    Write-Host "$Code count=$Total latest=$Last"
}

function Read-Probe([int]$Count, [string]$Code, [int]$Distinct = $Count) {
    $received = [Collections.Generic.List[object]]::new()
    Wait-Condition "observe $Count routed events" {
        $batch = Invoke-BrokerApi 'queues/%2F/probe/get' POST @{
            count = 100; ackmode = 'ack_requeue_false'; encoding = 'auto'; truncate = 4096
        }
        foreach ($item in $batch) {
            $event = ConvertFrom-Json $item.payload -DateKind String
            if ($event.code -cne $Code -or $event.eventType -cne 'REDIRECT_REQUESTED' -or
                $item.routing_key -cne $key -or $item.properties.delivery_mode -ne 2) {
                throw 'Unexpected probe event'
            }
            $received.Add($event)
        }
        $received.Count -ge $Count
    }
    if ($received.Count -ne $Count -or @($received.eventId | Sort-Object -Unique).Count -ne $Distinct) {
        throw 'Unexpected event count or duplicate identities'
    }
    return $received
}

function Wait-Broker {
    Wait-Condition 'RabbitMQ management' {
        try { (Invoke-BrokerApi 'overview').rabbitmq_version -eq '4.4.2' } catch { $false }
    } 60
}

function Wait-Drained {
    Wait-Condition 'queue drained and deliveries acknowledged' {
        $state = Invoke-BrokerApi "queues/%2F/$queue"
        $state.consumers -ge 1 -and $state.messages_ready -eq 0 -and $state.messages_unacknowledged -eq 0
    }
}

$oldPg = $env:POSTGRES_PASSWORD
$oldRabbit = $env:RABBITMQ_DEFAULT_PASS
try {
    docker info --format '{{.ServerVersion}}'
    if ($LASTEXITCODE) { throw 'Docker is unavailable' }
    $brokerPassword = [guid]::NewGuid().ToString('N')
    $env:RABBITMQ_DEFAULT_PASS = $brokerPassword
    $broker = Start-FixtureContainer 'broker' @(
        '-e','RABBITMQ_DEFAULT_USER=pulse','-e','RABBITMQ_DEFAULT_PASS',
        '-p','127.0.0.1::5672','-p','127.0.0.1::15672','rabbitmq:4.4.2-management-alpine'
    )
    $amqpPort = Get-LocalPort $broker 5672
    $management = "http://127.0.0.1:$(Get-LocalPort $broker 15672)"
    $auth = @{Authorization='Basic ' + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("pulse:$brokerPassword"))}
    $db = @{}
    $passwords = @{}
    foreach ($name in 'link','analytics') {
        $passwords[$name] = [guid]::NewGuid().ToString('N')
        $env:POSTGRES_PASSWORD = $passwords[$name]
        $db[$name] = Start-FixtureContainer $name @(
            '-e','POSTGRES_PASSWORD','-e',"POSTGRES_USER=$name",'-e',"POSTGRES_DB=$name",
            '-p','127.0.0.1::5432','--tmpfs','/var/lib/postgresql/data','postgres:17.12-alpine'
        )
        Wait-Condition "$name database" {
            docker exec $db[$name] pg_isready -h 127.0.0.1 -U $name -d $name | Out-Null
            $LASTEXITCODE -eq 0
        }
    }
    $env:POSTGRES_PASSWORD = $null
    $env:RABBITMQ_DEFAULT_PASS = $null
    Wait-Broker
    $link = Start-FixtureService 'link' $db.link $passwords.link
    $exchange = Invoke-BrokerApi 'exchanges/%2F/linkpulse.events'
    if (!$exchange.durable -or $exchange.type -ne 'direct') { throw 'Expected a durable direct exchange' }
    # The first management sample can lag the declaration.
    Wait-Condition 'durable standalone queue with zero consumers' {
        $state = Invoke-BrokerApi "queues/%2F/$queue"
        $state.durable -and $state.consumers -eq 0
    }

    # A private second binding observes the exact occurrence timestamp independently.
    Invoke-BrokerApi 'queues/%2F/probe' PUT @{durable=$true; arguments=@{}} | Out-Null
    Invoke-BrokerApi 'bindings/%2F/e/linkpulse.events/q/probe' POST @{routing_key=$key; arguments=@{}} | Out-Null

    $offline = New-FixtureLink
    Invoke-RedirectCheck "/api/v1/links/$offline" 200
    Invoke-RedirectCheck "/r/$offline" 302 HEAD
    Invoke-RedirectCheck "/r/$offline;bad" 404
    Invoke-RedirectCheck '/r/invalid!' 404
    Invoke-RedirectCheck '/r/Unknown1' 404
    1..3 | ForEach-Object { Invoke-RedirectCheck "/r/$offline" }
    $backlog = @(Read-Probe 3 $offline)
    Wait-Condition 'three queued redirects before Analytics startup' {
        $state = Invoke-BrokerApi "queues/%2F/$queue"
        $state.consumers -eq 0 -and $state.messages_ready -eq 3
    }
    Write-Host 'No Analytics process. Three valid GETs, three queued events, no extra events.'
    $analytics = Start-FixtureService 'analytics' $db.analytics $passwords.analytics
    Wait-Drained
    Wait-Statistics $offline 3 ($backlog[-1].occurredAt)

    $code = New-FixtureLink
    Wait-Statistics $code 0 ''
    Invoke-RedirectCheck "/r/$code"
    $first = Read-Probe 1 $code
    Wait-Statistics $code 1 $first.occurredAt
    1..4 | ForEach-Object { Invoke-RedirectCheck "/r/$code" }
    $events = @(Read-Probe 4 $code)
    $latest = $events[-1].occurredAt
    Wait-Statistics $code 5 $latest
    $duplicate = @{properties=@{content_type='application/json';delivery_mode=2}; routing_key=$key
        payload=($first | ConvertTo-Json -Compress);payload_encoding='string'}
    foreach ($i in 1,2) {
        if (!(Invoke-BrokerApi 'exchanges/%2F/linkpulse.events/publish' POST $duplicate).routed) {
            throw 'Replay failed to route'
        }
    }
    $null = Read-Probe 2 $code 1
    Wait-Condition 'broker observed acknowledgements for all ten deliveries' {
        (Invoke-BrokerApi "queues/%2F/$queue").message_stats.ack -eq 10
    }
    Wait-Drained
    Wait-Statistics $code 5 $latest
    Write-Host 'Duplicate replay preserved the total.'

    docker exec $broker rabbitmqctl --timeout 30 stop_app
    if ($LASTEXITCODE) { throw 'Could not stop isolated broker application' }
    $outage = New-FixtureLink
    1..5 | ForEach-Object { Invoke-RedirectCheck "/r/$outage" }
    $linkLog = "link-service/target/$run.log"
    Wait-Condition 'observable publication failures' {
        @(Select-String -Path $linkLog -Pattern 'Redirect publication outcome=').Count -ge 5
    }
    Select-String -Path $linkLog -Pattern 'Redirect publication outcome=' | ForEach-Object { Write-Host $_.Line }
    $health = Invoke-RestMethod "$link/actuator/health" -SkipHttpErrorCheck -TimeoutSec 5
    if ($health.status -ne 'DOWN') { throw 'Expected aggregate health to reflect the broker outage' }
    Write-Host "Five redirects succeeded during broker outage. Link aggregate health: $($health.status)"
    docker exec $broker rabbitmqctl --timeout 30 start_app
    if ($LASTEXITCODE) { throw 'Could not restart broker application' }
    Wait-Broker
    Wait-Drained
    Wait-Statistics $outage 0 ''
    Invoke-RedirectCheck "/r/$outage"
    $recovered = Read-Probe 1 $outage
    Wait-Statistics $outage 1 $recovered.occurredAt
    Wait-Drained
    Wait-Condition 'both aggregate health checks recovered' {
        (Invoke-RestMethod "$link/actuator/health" -SkipHttpErrorCheck -TimeoutSec 5).status -eq 'UP' -and
        (Invoke-RestMethod "$analytics/actuator/health" -SkipHttpErrorCheck -TimeoutSec 5).status -eq 'UP'
    }
    Write-Host 'PASS: five outage events lost, one subsequent event routed and persisted.'
} finally {
    $env:POSTGRES_PASSWORD = $oldPg
    $env:RABBITMQ_DEFAULT_PASS = $oldRabbit
    $client.Dispose()
    foreach ($process in $apps) {
        if (!$process.HasExited) { $process.Kill(); $process.WaitForExit() }
        $process.Dispose()
    }
    foreach ($id in $containers) { docker stop -t 5 $id | Out-Null }
    # The daemon can still be removing --rm containers when stop returns.
    Wait-Condition "fixture cleanup for $run" {
        $remaining = docker ps -aq --filter "label=linkpulse.run=$run"
        if ($LASTEXITCODE) { throw "Cannot verify fixture cleanup for $run" }
        !$remaining
    } 15
    Write-Host "Removed $run fixtures"
}
