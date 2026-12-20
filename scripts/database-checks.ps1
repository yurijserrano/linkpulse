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
