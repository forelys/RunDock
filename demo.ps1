param([string]$BaseUrl = 'http://127.0.0.1:18080')

$ErrorActionPreference = 'Stop'
$workspace = Invoke-RestMethod -Method Post -Uri "$BaseUrl/workspaces"
$runs = "$BaseUrl/workspaces/$($workspace.workspaceId)/runs"
Write-Output "Workspace: $($workspace.workspaceId)"

function Submit-RunDockTest([string]$Key, [string]$Scenario) {
    $body = @{requestId = $Key; scenario = $Scenario} | ConvertTo-Json
    Invoke-RestMethod -Method Post -Uri $runs -ContentType 'application/json' -Body $body
}

$first = Submit-RunDockTest 'a' 'ROUND_EACH'
$retry = Submit-RunDockTest 'a' 'ROUND_EACH'
try {
    Submit-RunDockTest 'a' 'BALANCE_LAST'
    throw 'Expected HTTP 409 for the changed input.'
} catch {
    if ([int]$_.Exception.Response.StatusCode -ne 409) { throw }
    Write-Output 'a + changed input -> HTTP 409 (expected)'
}
$second = Submit-RunDockTest 'b' 'BALANCE_LAST'
$history = Invoke-RestMethod -Uri $runs
$first, $retry, $second | Select-Object requestId,runId,scenario,
    @{Name='actual'; Expression={$_.report.actual}},
    @{Name='passed'; Expression={$_.report.passed}} | Format-Table -AutoSize

if ($first.runId -ne $retry.runId -or $first.runId -eq $second.runId -or
    $first.report.passed -or -not $second.report.passed -or $history.Count -ne 2) {
    throw 'Unexpected execution results.'
}
Write-Output "History: $($history.Count) runs. GET $runs"
