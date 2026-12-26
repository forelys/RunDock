param([string]$BaseUrl = 'http://127.0.0.1:18080')
$ErrorActionPreference = 'Stop'
$workspace = Invoke-RestMethod -Method Post -Uri "$BaseUrl/workspaces"
$root = "$BaseUrl/workspaces/$($workspace.workspaceId)"
$clock = [Diagnostics.Stopwatch]::StartNew()
function Write-RunDockEvent([string]$Event) {
    Write-Output ("{0,7} ms  {1}" -f $clock.ElapsedMilliseconds, $Event)
}
try {
    $body = @{requestId='demo'; scenario='SLOW'} | ConvertTo-Json
    $run = Invoke-RestMethod -Method Post -Uri "$root/runs" -ContentType application/json -Body $body
    if (!$run.state) { throw 'Start the service with the mysql profile.' }
    Write-RunDockEvent "$($run.runId) $($run.state)"
    do {
        $history = Invoke-RestMethod -Uri "$root/runs"
        if ($clock.Elapsed.TotalSeconds -gt 30) { throw 'Timed out waiting for start.' }
        Start-Sleep -Milliseconds 200
    } while ($history[0].state -eq 'QUEUED')
    Write-RunDockEvent $history[0].state
    $result = Invoke-RestMethod -Method Post -Uri "$root/runs/$($run.runId)/cancel"
    Write-RunDockEvent "cancel response $($result.state)"
    do {
        Start-Sleep -Milliseconds 400
        $history = Invoke-RestMethod -Uri "$root/runs"
        if ($clock.Elapsed.TotalSeconds -gt 80) { throw 'Stop not confirmed.' }
    } while ($history[0].state -in 'STOPPING','TIMING_OUT')
    Write-RunDockEvent "execution $($history[0].state)"
    if ($history[0].state -ne 'CANCELLED' -or $null -ne $history[0].report) {
        throw 'Expected cancellation without a report.'
    }
} finally {
    Invoke-RestMethod -Method Delete -Uri $root | Out-Null
}
