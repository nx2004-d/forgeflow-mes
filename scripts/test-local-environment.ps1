# In-process Docker stub only. Never talk to the daemon or load a project env file.
$ErrorActionPreference = 'Stop'
$removed = New-Object "System.Collections.Generic.List[string]"
$fixture = 'forgeflow-collab-test-fixture'
$network = "${fixture}_default"
$networkId = 'a' * 64
$check = Join-Path $PSScriptRoot 'local-environment.ps1'
$previousHost = $env:DOCKER_HOST
$previousContext = $env:DOCKER_CONTEXT

function docker {
    $global:LASTEXITCODE = 0
    $cmd = ($args -join ' ') -replace '^--context fixture ', ''
    switch -Wildcard ($cmd) {
        'context show' { 'fixture' }
        'context inspect *' {
            if ($case -eq 'remote') { 'ssh://fixture' } else { 'unix:///var/run/docker.sock' }
        }
        'network ls *' { "$network|bridge" }
        'network inspect *' {
            $label = if ($case -eq 'wrong-label') { 'other' } else { $fixture }
            $count = if ($case -eq 'endpoint') { 1 } else { 0 }
            "$networkId|$network|bridge|local|$label|default|$count"
        }
        'volume ls *' { "${fixture}_mysql"; "${fixture}_redis"; "${fixture}_valkey"; 'other_volume' }
        'ps -a *' {
            if ($case -eq 'stopped') { "other|exited|$network|" }
            if ($case -eq 'same') { "$fixture|running|$network|127.0.0.1:49082->80/tcp, 127.0.0.1:49080->8080/tcp" }
            if ($case -eq 'conflict') { 'other|running|other|127.0.0.1:49082->80/tcp' }
        }
        'ps -aq *' { '123' }
        'container inspect *' {
            if ($case -eq 'id-ref') { $networkId }
            elseif ($case -eq 'failure') { $global:LASTEXITCODE = 1 }
            else { 'other|other|abc|' }
        }
        'network rm *' { $removed.Add($cmd) }
        default { throw "Unexpected Docker command $cmd" }
    }
}

function Assert-Rejected([scriptblock]$Run, [string]$Message) {
    try { & $Run | Out-Null } catch {
        if ($_.Exception.Message -notlike "*$Message*") { throw }
        return
    }
    throw "Expected rejection for $case containing $Message"
}

try {
    $env:DOCKER_HOST = $null
    $env:DOCKER_CONTEXT = 'fixture'
    $case = 'empty'
    $report = & $check -WarningAction SilentlyContinue | Out-String
    if ($report -notmatch $network -or $report -notmatch "${fixture}_mysql" -or
        $report -notmatch "${fixture}_redis" -or $report -notmatch "${fixture}_valkey" -or $report -match 'other_volume') {
        throw 'Wrong inventory scope.'
    }
    foreach ($name in @('forgeflow-collab-dev', 'forgeflow-collab-test')) {
        Assert-Rejected { & $check -Project $name -RemoveUnusedNetwork } 'exact temporary'
    }
    $case = 'remote'
    Assert-Rejected { & $check } 'local Docker'
    $case = 'same'
    & $check -Project $fixture -Preflight | Out-Null
    $case = 'conflict'
    Assert-Rejected { & $check -Project $fixture -Preflight } '49082 in use'
    foreach ($case in @('wrong-label', 'endpoint', 'stopped')) {
        Assert-Rejected { & $check -Project $fixture -RemoveUnusedNetwork -WarningAction SilentlyContinue } 'No verified'
    }
    $case = 'id-ref'
    Assert-Rejected { & $check -Project $fixture -RemoveUnusedNetwork -WarningAction SilentlyContinue } 'still references'
    $case = 'failure'
    Assert-Rejected { & $check -Project $fixture -RemoveUnusedNetwork -WarningAction SilentlyContinue } 'Docker container failed'
    $case = 'empty'
    & $check -Project $fixture -RemoveUnusedNetwork -WhatIf -WarningAction SilentlyContinue | Out-Null
    if ($removed.Count) { throw 'Unexpected network removal.' }
    & $check -Project $fixture -RemoveUnusedNetwork -WarningAction SilentlyContinue | Out-Null
    if ($removed.Count -ne 1 -or $removed[0] -cne "network rm $networkId") { throw 'Wrong removal target.' }
    'Local environment checks passed (stub Docker).'
} finally {
    $env:DOCKER_HOST = $previousHost
    $env:DOCKER_CONTEXT = $previousContext
}
