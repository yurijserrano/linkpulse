# Loaded only by verify-compose.ps1 -Scaling in its disposable project.
# Issue each operation exactly once. Only read-only discovery probes are repeated.
function Start-GatewayRequest([string]$Path, [string]$Url, [string]$Method = 'GET') {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), "$gateway$Path")
    if ($Method -eq 'POST') {
        $body = ConvertTo-Json @{url=$Url} -Compress
        $request.Content = [Net.Http.StringContent]::new($body, [Text.Encoding]::UTF8, 'application/json')
    }
    # None of these values may influence the public URLs.
    $request.Headers.Host = 'client.invalid:9090'
    $request.Headers.Add('Forwarded', 'host=other.invalid;proto=https')
    $request.Headers.Add('X-Forwarded-Host', 'other.invalid')
    $request.Headers.Add('X-Forwarded-Proto', 'https')
    $request.Headers.Add('X-Forwarded-Prefix', '/other')
    return [pscustomobject]@{Request=$request; Task=$client.SendAsync($request)}
}

function Complete-GatewayRequest($Pending, [int]$Expected) {
    $response = $null
    try {
        $response = $Pending.Task.GetAwaiter().GetResult()
        $status = [int]$response.StatusCode
        if ($Expected -and $status -ne $Expected) { throw "Expected HTTP $Expected, received $status" }
        $body = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult()
        return [pscustomobject]@{
            Id = $response.Headers.GetValues('X-Request-Id') | Select-Object -First 1
            Status = $status
            Location = $response.Headers.Location.OriginalString
            NoStore = $response.Headers.CacheControl.NoStore
            Type = $response.Content.Headers.ContentType.MediaType
            Data = if ($body -and $response.Content.Headers.ContentType.MediaType -like '*json') {
                ConvertFrom-Json $body -DateKind String
            }
        }
    } finally {
        if ($response) { $response.Dispose() }
        $Pending.Request.Dispose()
    }
}

function Assert-Problem([string]$Path, [int]$Status, [string]$Url) {
    $method = if ($Url) { 'POST' } else { 'GET' }
    $r = Complete-GatewayRequest (Start-GatewayRequest $Path $Url $method) $Status
    if ($r.Type -ne 'application/problem+json' -or $r.Data.status -ne $Status -or
        !$r.Data.detail -or !$r.Data.title -or $r.Data.instance -cne $Path -or $r.Data.type -ne 'about:blank') {
        throw "Problem Details contract failed for $Path"
    }
}

function Get-Routes {
    $routes = @{}
    foreach ($line in (Invoke-Docker logs $initial.nginx)) {
        if ($line -match '^route ([0-9a-f]{32}) [A-Z]+ (\d+) ([0-9.]+:\d+) (\d+)$') {
            if ($Matches[2] -ne $Matches[4]) { throw 'Proxy changed upstream status' }
            $routes[$Matches[1]] = $Matches[3]
        }
    }
    return $routes
}

function Assert-Distribution($Responses, $Peers, [string]$Label) {
    $hits = foreach ($response in $Responses) {
        $address = $routes[$response.Id]
        if ($address -notin $Peers.Keys) { throw "Unexpected or missing peer for $Label $($response.Id)" }
        $address
    }
    foreach ($address in $Peers.Keys) {
        $count = @($hits -eq $address).Count
        if (!$count) { throw "No $Label requests on $address" }
        Write-Host "$Label $($Peers[$address].Name) $address hits=$count"
    }
}

function Get-Peers([string]$Name, [int]$Port, [int]$Count) {
    $ids = @(Invoke-Stack ps -q $Name)
    if ($ids.Count -ne $Count) { throw "Expected $Count replicas of $Name" }
    $peers = @{}
    foreach ($item in (Invoke-Docker inspect @ids | ConvertFrom-Json)) {
        Assert-Container $item
        $address = $item.NetworkSettings.Networks."${project}_gateway".IPAddress
        $peers["${address}:$Port"] = @{Id=$item.Id; Name=$item.Name.TrimStart('/'); Port=$Port}
    }
    if ($peers.Count -ne $Count) { throw "Missing distinct $Name addresses" }
    return $peers
}

function Wait-Discovery {
    $watch = [Diagnostics.Stopwatch]::StartNew()
    $failures = [Collections.Generic.List[int]]::new()
    Wait-Condition 'both HTTP pools converge' {
        $batch = foreach ($i in 1..4) {
            foreach ($path in "/api/v1/links/$code","/api/v1/analytics/$code") {
                $response = Complete-GatewayRequest (Start-GatewayRequest $path) 0
                if ($response.Status -in 502,503,504) {
                    $failures.Add($response.Status)
                    Write-Host "Transient HTTP $($response.Status)"
                } elseif ($response.Status -ne 200 -or $response.Data.code -cne $code) {
                    throw "Unexpected discovery response $($response.Status)"
                }
                $response
            }
        }
        $current = Get-Routes
        $addresses = @($batch | ForEach-Object { $current[$_.Id] } | Sort-Object -Unique)
        $expected = @($links.Keys) + @($readers.Keys)
        !($batch.Status -ne 200) -and !(Compare-Object $addresses $expected) -and $watch.Elapsed.TotalSeconds -ge 5
    } 45
    Write-Host "Verified HTTP pools after $($watch.Elapsed.TotalSeconds.ToString('F1')) s of probing, transient errors=$($failures.Count)"
}

function Get-Counter($Peer, [string]$Metric, [string]$Outcome) {
    $url = "http://127.0.0.1:$($Peer.Port)/actuator/metrics/linkpulse.redirect.${Metric}?tag=outcome:$Outcome"
    $data = Invoke-Docker exec $Peer.Id curl -fsS --max-time 5 $url | ConvertFrom-Json
    $value = ($data.measurements | Where-Object statistic -eq 'COUNT').value
    if ($null -eq $value) { throw "Missing $Metric counter for $Outcome" }
    return [int]$value
}

function Assert-QueueTotals([int]$Expected) {
    Wait-Condition "RabbitMQ publish and ACK totals $Expected" {
        $q = Invoke-RestMethod "$management/api/queues/%2F/$queue" -Headers $auth -TimeoutSec 5
        $q.message_stats.publish -eq $Expected -and $q.message_stats.ack -eq $Expected -and
            $q.messages_ready -eq 0 -and $q.messages_unacknowledged -eq 0
    }
    Write-Host "Queue published=$Expected acknowledged=$Expected"
}

function Send-Fixture([string]$Id, [string]$Time, [string]$Code) {
    $event = @{eventId=$Id; occurredAt=$Time; code=$Code; eventType='REDIRECT_REQUESTED'}
    $message = @{
        properties = @{content_type='application/json'; delivery_mode=2}
        routing_key = 'redirect.requested.v1'
        payload = ConvertTo-Json $event -Compress
        payload_encoding = 'string'
    }
    $result = Invoke-RestMethod "$management/api/exchanges/%2F/linkpulse.events/publish" -Headers $auth `
        -Method Post -ContentType application/json -Body ($message | ConvertTo-Json -Depth 4) -TimeoutSec 5
    if (!$result.routed) { throw 'Event did not route' }
}

function Assert-ProxyIdentity {
    $id = Invoke-Stack ps -q nginx
    $started = Invoke-Docker inspect --format '{{.State.StartedAt}}' $id
    if ($id -ne $initial.nginx -or $started -ne $proxyStart) { throw 'Nginx restarted or replaced' }
    Write-Host "Nginx $($id.Substring(0,12)) started=$started"
}

function Set-Replicas([int]$Count) {
    # The first redirect already contributed to both JVMs' in-memory counters.
    Invoke-Stack up -d --no-deps --no-recreate --scale "link-service=$Count" --scale "analytics-service=$Count" `
        --wait --wait-timeout 120 link-service analytics-service
    Assert-ProxyIdentity
    $all = @(Invoke-Stack ps -q)
    if ($all.Count -ne (4 + 2 * $Count)) { throw 'Unexpected number of containers' }
    if ($Count -gt 1) {
        foreach ($service in 'link-service','analytics-service') {
            if ($initial[$service] -notin $all) { throw "Original $service replaced during scale-out" }
            Write-Host "Retained $service $($initial[$service].Substring(0,12)) during scale-out"
        }
    }
    $state = Invoke-Docker inspect --format '{{.State.Health.Status}}' @all
    if ($state -ne 'healthy') { throw 'Unhealthy container after scaling' }
    Write-Host "$($all.Count) healthy containers"
}

$proxyStart = Invoke-Docker inspect --format '{{.State.StartedAt}}' $initial.nginx
Assert-ProxyIdentity
foreach ($path in '/actuator/health','/actuator/metrics','/api/v1/links/a/b','/internal') {
    $denied = Complete-GatewayRequest (Start-GatewayRequest $path) 404
    if ($denied.Type -ne 'text/html') { throw "Expected gateway HTML for $path" }
}
Assert-Problem '/api/v1/links' 400 'ftp://example.org'
Assert-Problem '/api/v1/links/Unknown1' 404
$creation = Complete-GatewayRequest (Start-GatewayRequest '/api/v1/links' $destination POST) 201
$code = $creation.Data.code
if ($creation.Data.shortUrl -cne "$gateway/r/$code" -or $creation.Location -cne "$gateway/api/v1/links/$code") {
    throw 'Client headers changed the configured public URL'
}
$metadata = Complete-GatewayRequest (Start-GatewayRequest "/api/v1/links/$code") 200
if ($metadata.Data.url -cne $destination -or $metadata.Data.shortUrl -cne $creation.Data.shortUrl) {
    throw 'Unexpected metadata'
}
foreach ($invalid in 'bad!',"$code;bad","$code%3Bbad") {
    Assert-Problem "/api/v1/links/$invalid" 404
    Assert-Problem "/r/$invalid" 404
    Assert-Problem "/api/v1/analytics/$invalid" 400
}
$null = Complete-GatewayRequest (Start-GatewayRequest "/r/$code" '' HEAD) 302
Wait-Statistics 0
$r = Complete-GatewayRequest (Start-GatewayRequest "/r/${code}?campaign=test") 302
if ($r.Location -cne $destination -or !$r.NoStore) { throw 'Changed redirect headers' }
Wait-Statistics 1
Wait-Queue 0 1
Assert-QueueTotals 1
Write-Host "Gateway contract and public URL $gateway verified"

Set-Replicas 2
$links = Get-Peers link-service 8080 2
$readers = Get-Peers analytics-service 8081 2
Wait-Discovery
Wait-Queue 0 2

# Fixed request ordering can send every operation for a given key to its
# creator. Probe the original key on both peers separately from the load.
$sharedReads = foreach ($i in 1..6) {
    $read = Complete-GatewayRequest (Start-GatewayRequest "/api/v1/links/$code") 200
    if ($read.Data.url -cne $destination -or $read.Data.code -cne $code) { throw 'Shared metadata mismatch' }
    $read
}
$sharedRedirects = foreach ($i in 1..5) {
    $hit = Complete-GatewayRequest (Start-GatewayRequest "/r/$code") 302
    if ($hit.Location -cne $destination) { throw 'Shared destination changed' }
    $hit
}
$routes = Get-Routes
Assert-Distribution $sharedReads $links 'shared key metadata'
Assert-Distribution $sharedRedirects $links 'shared key redirect'
if ($routes[$creation.Id] -notin $links.Keys) { throw 'Unknown original creator' }
Write-Host "Original creator $($routes[$creation.Id])"
Wait-Statistics 6

# Eight independent requests in flight per wave, with no automatic redirects.
$urls = 1..8 | ForEach-Object { "https://example.org/item/$_%2Fa?q=x%20y#part" }
$pending = foreach ($url in $urls) { Start-GatewayRequest '/api/v1/links' $url POST }
$writes = foreach ($op in $pending) { Complete-GatewayRequest $op 201 }
$codes = @($writes.Data.code)
if (($codes | Sort-Object -CaseSensitive -Unique).Count -ne 8) { throw 'Non-unique codes' }
$reads = for ($i = 0; $i -lt 8; $i++) {
    $key = $codes[$i]
    if ($key -cnotmatch '^[A-Za-z0-9]{8}$' -or $writes[$i].Data.url -cne $urls[$i] -or
        $writes[$i].Data.shortUrl -cne "$gateway/r/$key" -or $writes[$i].Location -cne "$gateway/api/v1/links/$key") {
        throw 'Unexpected creation response'
    }
    foreach ($j in 1..2) {
        $read = Complete-GatewayRequest (Start-GatewayRequest "/api/v1/links/$key") 200
        if ($read.Data.url -cne $urls[$i] -or $read.Data.code -cne $key) { throw 'Unexpected overwrite' }
        $read
    }
}
$redirects = foreach ($wave in 1..3) {
    $pending = foreach ($key in $codes) { Start-GatewayRequest "/r/$key" }
    for ($i = 0; $i -lt 8; $i++) {
        $result = Complete-GatewayRequest $pending[$i] 302
        if (!$result.NoStore -or $result.Location -cne $urls[$i]) { throw 'Invalid shared redirect' }
        $result
    }
}
Assert-QueueTotals 30
$queries = foreach ($key in $codes) {
    foreach ($j in 1..2) {
        $query = Complete-GatewayRequest (Start-GatewayRequest "/api/v1/analytics/$key") 200
        if ($query.Data.totalRedirects -ne 3 -or $query.Data.code -cne $key -or !$query.Data.lastRedirectAt) {
            throw "Incorrect count for $key"
        }
        $query
    }
}
$routes = Get-Routes
Assert-Distribution $writes $links 'POST 201'
Assert-Distribution $reads $links 'metadata 200'
Assert-Distribution $redirects $links 'redirect 302'
Assert-Distribution $queries $readers 'analytics 200'

$submitted = $routed = $registered = 0
foreach ($p in $links.Values) {
    $admitted = Get-Counter $p publication submitted
    $sent = Get-Counter $p publication routed
    $submitted += $admitted
    $routed += $sent
    Write-Host "$($p.Name) submitted=$admitted routed=$sent"
    if ($sent -lt 2 -or $admitted -ne $sent) { throw 'Unexpected publisher outcome' }
}
foreach ($p in $readers.Values) {
    $stored = Get-Counter $p consumption REGISTERED
    if ($stored -lt 2) { throw 'Consumer did not process the controlled load' }
    $registered += $stored
    Write-Host "$($p.Name) registered=$stored"
}
if ($submitted -ne 30 -or $routed -ne 30 -or $registered -ne 30) { throw 'Event reconciliation failed' }

# Commit the newest event first. Replay its identity through the actual exchange.
$id = [guid]::NewGuid().ToString()
$latest = '2026-12-18T20:00:00Z'
Send-Fixture $id $latest 'Replay01'
Assert-QueueTotals 31
Send-Fixture ([guid]::NewGuid().ToString()) '2026-12-18T19:00:00Z' 'Replay01'
foreach ($i in 1..6) { Send-Fixture $id $latest 'Replay01' }
Send-Fixture $id '2026-12-18T22:00:00Z' 'Replay02'
Assert-QueueTotals 39
$duplicates = 0
foreach ($p in $readers.Values) {
    $dup = Get-Counter $p consumption DUPLICATE
    Write-Host "$($p.Name) duplicates=$dup"
    if (!$dup) { throw 'Expected duplicate handling in both JVMs' }
    $duplicates += $dup
}
if ($duplicates -ne 7) { throw 'Unexpected duplicate count' }
$results = foreach ($i in 1..6) {
    $r = Complete-GatewayRequest (Start-GatewayRequest '/api/v1/analytics/Replay01') 200
    if ($r.Data.totalRedirects -ne 2 -or $r.Data.lastRedirectAt -cne $latest) { throw 'Replay or ordering failure' }
    $r
}
$routes = Get-Routes
Assert-Distribution $results $readers 'replay statistics'
$other = Complete-GatewayRequest (Start-GatewayRequest '/api/v1/analytics/Replay02') 200
if ($other.Data.totalRedirects -ne 0) { throw 'Conflicting event changed the original' }

$ids = @(Invoke-Stack ps -q)
Invoke-Docker stats --no-stream --format '{{.Name}} {{.MemUsage}} {{.CPUPerc}}' @ids
Set-Replicas 1
$links = Get-Peers link-service 8080 1
$readers = Get-Peers analytics-service 8081 1
Wait-Discovery
Wait-Queue 0 1
Wait-Statistics 6
Assert-Redirect
Wait-Statistics 7
Assert-QueueTotals 40
Assert-ProxyIdentity
Write-Host 'PASS: gateway, dynamic scaling, competing consumers, idempotency and scale-in'
