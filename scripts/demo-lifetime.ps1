param([string]$BaseUrl = 'http://127.0.0.1:18080')
$ErrorActionPreference = 'Stop'

function Submit-WorkspaceSample([string]$Uri, [string]$Key, [string]$Scenario) {
    $body = @{requestId=$Key; scenario=$Scenario} | ConvertTo-Json
    Invoke-RestMethod -Method Post -Uri "$Uri/runs" -ContentType 'application/json' -Body $body
}

$once = Invoke-RestMethod -Method Post -Uri "$BaseUrl/workspaces?mode=ONCE"
$uri = "$BaseUrl/workspaces/$($once.workspaceId)"
try {
    $failed = Submit-WorkspaceSample $uri 'a' 'EXIT_7'
    $retry = Submit-WorkspaceSample $uri 'a' 'EXIT_7'
    $state = Invoke-RestMethod -Uri $uri
    if ($state.state -ne 'RELEASED' -or $failed.exitCode -ne 7 -or $failed.runId -ne $retry.runId) {
        throw 'Single-use cleanup or replay failed.'
    }
    Write-Output "ONCE released, replayed run $($retry.runId)"
} finally {
    Invoke-RestMethod -Method Delete -Uri $uri | Out-Null
}

$multi = Invoke-RestMethod -Method Post -Uri "$BaseUrl/workspaces"
$uri = "$BaseUrl/workspaces/$($multi.workspaceId)"
try {
    $first = Submit-WorkspaceSample $uri 'a' 'ROUND_EACH'
    $before = Invoke-RestMethod -Uri $uri
    $after = Invoke-RestMethod -Method Post -Uri "$uri/renew"
    $second = Submit-WorkspaceSample $uri 'b' 'BALANCE_LAST'
    if ($after.version -le $before.version -or $first.report.passed -or -not $second.report.passed) {
        throw 'Multi-round renewal or execution failed.'
    }
    Write-Output "MULTI renewed until $($after.expiresAt), total $($second.report.actual)"
} finally {
    Invoke-RestMethod -Method Delete -Uri $uri | Out-Null
}
