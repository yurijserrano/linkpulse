# Loaded by verify-compose.ps1 on a fresh disposable stack before other traffic.
function Wait-DeadQueue([int]$Ready) {
    Wait-Condition "dead queue ready=$Ready" {
        $dead = Invoke-RestMethod "$management/api/queues/%2F/$queue.dead" -Headers $auth -TimeoutSec 5
        $dead.messages_ready -eq $Ready -and $dead.messages_unacknowledged -eq 0
    }
}

function Get-DeadEventIds([string]$ExpectedCode) {
    # Return inspected deliveries to the dead queue. Never publish them back to the main queue.
    $batch = Invoke-RestMethod "$management/api/queues/%2F/$queue.dead/get" -Headers $auth -TimeoutSec 5 `
        -Method Post -ContentType application/json -Body '{"count":4,"ackmode":"ack_requeue_true","encoding":"auto"}'
    if ($batch.Count -ne 3) { throw 'Expected exactly three dead letters' }
    foreach ($item in $batch) {
        $event = ConvertFrom-Json $item.payload -DateKind String
        $deaths = $item.properties.headers.'x-death'
        if ($event.code -cne $ExpectedCode -or $event.eventType -cne 'REDIRECT_REQUESTED' -or
            $event.eventId -cne ([guid]$event.eventId).ToString() -or $item.properties.message_id -cne $event.eventId -or
            $deaths.Count -ne 1 -or $deaths[0].queue -cne $queue -or $deaths[0].reason -cne 'rejected' -or
            $deaths[0].count -ne 1) { throw 'Unexpected dead-letter identity or rejection history' }
        $event.eventId
    }
}

function Test-AnalyticsDatabaseOutage {
    $created = Invoke-RestMethod "$gateway/api/v1/links" -Method Post -ContentType application/json `
        -Body (@{url=$destination} | ConvertTo-Json) -TimeoutSec 5
    $code = $created.code
    Assert-Metadata
    Wait-Statistics 0
    Wait-Queue 0 1
    Wait-DeadQueue 0

    Invoke-Stack stop analytics-db
    if ((Get-Health analytics-service '/readiness') -ne 'DOWN' -or (Get-Health analytics-service '/database') -ne 'DOWN' -or
        (Get-Health analytics-service '/liveness') -ne 'UP' -or (Get-Health analytics-service '/broker') -ne 'UP') {
        throw 'Unexpected Analytics database failure health'
    }
    Assert-Health link-service UP
    Write-Host 'Analytics database offline: readiness and database DOWN, liveness and broker UP, Link UP'
    1..3 | ForEach-Object { Assert-Redirect }
    Wait-DeadQueue 3
    Wait-Queue 0 1
    $ids = @(Get-DeadEventIds $code | Sort-Object -Unique)
    if ($ids.Count -ne 3) { throw 'Expected distinct dead-letter IDs' }
    Write-Host "DLQ rejected once each: $ids"
    foreach ($outcome in 'retry','retries-exhausted') {
        $url = "http://127.0.0.1:8081/actuator/metrics/linkpulse.redirect.consumption?tag=outcome:$outcome"
        $metric = Invoke-Stack exec -T analytics-service curl -fsS --max-time 5 $url | ConvertFrom-Json
        $value = ($metric.measurements | Where-Object statistic -eq 'COUNT').value
        $expected = if ($outcome -eq 'retry') { 6 } else { 3 }
        if ($value -ne $expected) { throw "Unexpected $outcome count $value" }
        Write-Host "$outcome=$value"
    }

    Invoke-Stack start analytics-db
    Wait-Condition 'Analytics database recovery' { (Get-Health analytics-service '/readiness') -eq 'UP' }
    Wait-Statistics 0
    Assert-Redirect
    Wait-Statistics 1
    Wait-Queue 0 1
    Wait-DeadQueue 3
    $remaining = @(Get-DeadEventIds $code)
    if (Compare-Object $ids $remaining) { throw 'Dead-letter identities changed during recovery' }
    Wait-DeadQueue 3
    Write-Host 'Analytics ready again. Three dead letters retained and only the new redirect counted.'
}

function Assert-LinkPersistenceFailure([string]$Path, [string]$Method = 'GET') {
    $request = [Net.Http.HttpRequestMessage]::new([Net.Http.HttpMethod]::new($Method), "$gateway$Path")
    if ($Method -eq 'POST') {
        $request.Content = [Net.Http.StringContent]::new('{"url":"https://example.org/failed-create"}',
            [Text.Encoding]::UTF8, 'application/json')
    }
    $response = $null
    try {
        $watch = [Diagnostics.Stopwatch]::StartNew()
        $response = $client.Send($request)
        $elapsed = $watch.ElapsedMilliseconds
        $problem = $response.Content.ReadAsStringAsync().GetAwaiter().GetResult() | ConvertFrom-Json
        $fields = 'type','title','status','detail','instance'
        if ([int]$response.StatusCode -ne 500 -or $elapsed -ge 10000 -or $response.Headers.Location -or
            $response.Content.Headers.ContentType.MediaType -ne 'application/problem+json' -or
            (Compare-Object $fields $problem.PSObject.Properties.Name -CaseSensitive) -or
            $problem.type -cne 'about:blank' -or $problem.title -cne 'Internal Server Error' -or
            $problem.status -ne 500 -or $problem.instance -cne $Path -or
            $problem.detail -cne 'Unable to process the link.') {
            throw "Unexpected persistence response for $Method $Path"
        }
        Write-Host "$Method $Path 500 application/problem+json in $elapsed ms"
    } finally {
        if ($response) { $response.Dispose() }
        $request.Dispose()
    }
}

function Test-LinkDatabaseOutage {
    $created = Invoke-RestMethod "$gateway/api/v1/links" -Method Post -ContentType application/json `
        -Body (@{url=$destination} | ConvertTo-Json) -TimeoutSec 5
    $code = $created.code
    Assert-Metadata
    Wait-Statistics 0
    Invoke-Stack stop links-db
    if ((Get-Health link-service '/database') -ne 'DOWN' -or (Get-Health link-service '/liveness') -ne 'UP') {
        throw 'Unexpected Link database failure health'
    }
    # Match the Dockerfile probe budget and time the HTTP exchange inside the container.
    $probe = Invoke-Stack exec -T link-service curl -sS --max-time 4 -w '\n%{http_code} %{time_total}' `
        http://127.0.0.1:8080/actuator/health/readiness
    if ($probe[-1] -notlike '503 *' -or ($probe[0] | ConvertFrom-Json).status -ne 'DOWN') {
        throw 'Expected Link readiness DOWN within four seconds'
    }
    Write-Host "Link database DOWN, liveness UP, readiness DOWN (status and seconds: $($probe[-1]))"
    Assert-LinkPersistenceFailure '/api/v1/links' POST
    Assert-LinkPersistenceFailure "/api/v1/links/$code"
    Assert-LinkPersistenceFailure "/r/$code"
    Assert-Health analytics-service UP
    Wait-Statistics 0

    Invoke-Stack start links-db
    Wait-Condition 'Link database recovery' { (Get-Health link-service '/readiness') -eq 'UP' }
    Assert-Health link-service UP
    Assert-Metadata
    $rows = Invoke-Stack exec -T links-db psql -U $env:LINK_DB_USERNAME -d $env:LINK_DB_NAME -Atc `
        "SELECT COUNT(*) FROM links WHERE destination_url = 'https://example.org/failed-create'"
    if ($rows -ne '0') { throw 'Unexpected stored link from failed POST' }
    Wait-Statistics 0
    Assert-Redirect
    Wait-Statistics 1
    Wait-Queue 0 1
    Write-Host 'Link recovered. No failed creation persisted. Only the successful redirect counted.'
}
