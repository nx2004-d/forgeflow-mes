# Read-only unless an exact temporary test project and -RemoveUnusedNetwork are both supplied.
[CmdletBinding(SupportsShouldProcess)]
param(
    [ValidatePattern('^forgeflow-collab-(dev|test(-[a-z0-9]+)*)$')]
    [string]$Project,
    [ValidateRange(0,9000)][int]$TestPortOffset = 0,
    [switch]$Preflight,
    [switch]$RemoveUnusedNetwork
)

$ErrorActionPreference = 'Stop'
if ($TestPortOffset -and $Project -cnotmatch '^forgeflow-collab-test(-[a-z0-9]+)+\z') {
    throw 'TestPortOffset requires a dedicated test project.'
}
if ($RemoveUnusedNetwork -and ($Preflight -or $Project -cnotmatch '^forgeflow-collab-test(-[a-z0-9]+)+\z')) {
    throw 'Cleanup requires an exact temporary forgeflow-collab-test-<suffix> project without -Preflight.'
}
if ($Preflight -and !$Project) { throw 'Preflight requires -Project.' }

function Invoke-InventoryDocker {
    $result = & docker @connection @args 2>$null
    if ($LASTEXITCODE -ne 0) { throw "Docker $($args[0]) failed. Check Docker Desktop and retry." }
    return $result
}

# Pin the local endpoint for the entire inspection, including an optional removal.
$connection = @()
if ($env:DOCKER_HOST -and !$env:DOCKER_CONTEXT) {
    $endpoint = $env:DOCKER_HOST
    $connection = @('--host', $endpoint)
} else {
    $context = Invoke-InventoryDocker context show
    if ($context -cnotmatch '^[a-zA-Z0-9][a-zA-Z0-9_.-]*$') { throw 'Invalid Docker context.' }
    $endpoint = Invoke-InventoryDocker context inspect $context --format '{{.Endpoints.docker.Host}}'
    $connection = @('--context', $context)
}
if ($endpoint -cnotin @('npipe:////./pipe/docker_engine', 'npipe:////./pipe/dockerDesktopLinuxEngine',
        'unix:///var/run/docker.sock', 'unix:///private/var/run/docker.sock', "unix://$HOME/.docker/run/docker.sock")) {
    throw 'Use a local Docker Desktop or Docker Engine socket.'
}

$projectPattern = '^forgeflow-collab-(dev|test(-[a-z0-9]+)*)$'
$networkName = "${Project}_default"
$issues = @()
$drives = @((Get-Item -LiteralPath $PSScriptRoot).PSDrive.Name, ($env:SystemDrive -replace ':$', ''))
foreach ($drive in ($drives | Where-Object { $_ } | Select-Object -Unique)) {
    $free = (Get-PSDrive -Name $drive).Free
    if ($null -eq $free) { Write-Warning "Unknown free space on $drive"; continue }
    "Host drive $drive free: $([math]::Round($free / 1GB, 1)) GiB"
    if ($free -lt 5GB) { Write-Warning "Low disk space on $drive. Check host and Docker storage before building." }
}

$format = '{{.Label `com.docker.compose.project`}}|{{.State}}|{{.Networks}}|{{.Ports}}'
$containers = @(Invoke-InventoryDocker ps -a --no-trunc --format $format | ForEach-Object {
    $owner, $state, $networks, $ports = $_ -split '\|', 4
    [pscustomobject]@{ Project=$owner; State=$state; Networks=($networks -split ','); Ports=$ports }
})
$listeners = [Net.NetworkInformation.IPGlobalProperties]::GetIPGlobalProperties().GetActiveTcpListeners().Port
$targets = if (!$Project) { 'forgeflow-collab-dev', 'forgeflow-collab-test' } else { $Project }
foreach ($target in $targets) {
    $ports = if ($target -eq 'forgeflow-collab-dev') { 48080, 48082 } else { (49080+$TestPortOffset), (49082+$TestPortOffset) }
    foreach ($port in $ports) {
        $publishers = @($containers | Where-Object { $_.State -eq 'running' -and $_.Ports -match ":$port->\d+/tcp" })
        if ($publishers.Count -eq 1 -and $publishers[0].Project -ceq $target) {
            "$target TCP $port already published by this project"
        } elseif ($publishers.Count -or $port -in $listeners) {
            $owner = if ($publishers.Count -eq 1 -and $publishers[0].Project -cmatch $projectPattern) {
                $publishers[0].Project
            } else { 'another listener' }
            $issues += "$target TCP $port in use by $owner. Check that listener before starting."
        } else {
            "$target TCP $port available"
        }
    }
}

$networks = @(Invoke-InventoryDocker network ls --format '{{.Name}}|{{.Driver}}')
$bridges = @($networks -cmatch '\|bridge$').Count
"Docker bridge networks: $bridges"
if ($bridges -ge 25) {
    Write-Warning 'Many bridge networks. If Docker runs out of address pools, check unused temporary test networks.'
}
$names = @($networks -replace '\|.*$', '' | Where-Object {
    $_ -cmatch '^forgeflow-collab-(dev|test(-[a-z0-9]+)*)_default$' -and (!$Project -or $_ -ceq $networkName)
})
if ($Project -and !$names.Count) { "$networkName absent. Compose will need a free address pool." }
$removeId = $null
if ($names.Count) {
    $format = '{{.Id}}|{{.Name}}|{{.Driver}}|{{.Scope}}|{{index .Labels `com.docker.compose.project`}}|{{index .Labels `com.docker.compose.network`}}|{{len .Containers}}'
    foreach ($row in (Invoke-InventoryDocker network inspect --format $format @names)) {
        $fields = $row -split '\|'
        if ($fields.Count -ne 7 -or $fields[1] -cnotin $names) { throw 'Invalid Docker network metadata.' }
        $id, $name, $driver, $scope, $owner, $key, $endpoints = $fields
        $expected = $name -creplace '_default$', ''
        $refs = @($containers | Where-Object { $_.Project -ceq $expected -or $name -cin $_.Networks })
        "$name endpoints=$endpoints related-containers=$($refs.Count)"
        if ($owner -cne $expected -or $key -cne 'default' -or $driver -cne 'bridge' -or $scope -cne 'local') {
            $issues += "Unexpected ownership or driver for $name."
        } elseif ($name -ceq $networkName -and $endpoints -ceq '0' -and !$refs.Count -and $id -cmatch '^[0-9a-f]{64}$') {
            $removeId = $id
        }
    }
}
foreach ($group in ($containers | Where-Object {
    $_.Project -cmatch $projectPattern -and (!$Project -or $_.Project -ceq $Project)
} | Group-Object Project,State)) {
    "Containers $($group.Name): $($group.Count)"
}
foreach ($volume in (Invoke-InventoryDocker volume ls --format '{{.Name}}')) {
    if ($volume -cmatch '^(forgeflow-collab-(dev|test(-[a-z0-9]+)*))_(mysql|redis|valkey|runtime)$' -and
        (!$Project -or $Matches[1] -ceq $Project)) { "Retained volume $volume" }
}
if ($issues.Count) {
    if ($Preflight) { throw ($issues -join ' ') }
    foreach ($issue in $issues) { Write-Warning $issue }
}
if ($RemoveUnusedNetwork) {
    if (!$removeId) { throw "No verified unused network for $Project. Keep networks used by stopped containers." }
    # Network inspect alone can miss stopped containers, including references by network ID.
    $ids = @(Invoke-InventoryDocker ps -aq --no-trunc)
    if ($ids.Count) {
        $format = '{{.HostConfig.NetworkMode}}|{{range $name, $net := .NetworkSettings.Networks}}{{$name}}|{{$net.NetworkID}}|{{end}}'
        $rows = @(Invoke-InventoryDocker container inspect --format $format @ids)
        if ($rows.Count -ne $ids.Count) { throw 'Incomplete container inspection.' }
        foreach ($row in $rows) {
            foreach ($ref in ($row -split '\|')) {
                if ($ref -ceq $networkName -or ($ref -cmatch '^[a-f0-9]+$' -and $removeId.StartsWith($ref))) {
                    throw "A container still references $networkName."
                }
            }
        }
    }
    if ($PSCmdlet.ShouldProcess($networkName, 'Remove unused temporary Docker network')) {
        Invoke-InventoryDocker network rm $removeId
    }
}
