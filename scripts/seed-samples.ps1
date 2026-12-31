#Requires -Version 7.0
[CmdletBinding()]
param(
    [ValidateSet('dev', 'test')]
    [string]$Environment = 'dev',

    [switch]$VerifyOnly,

    [string]$DockerContext
)

$ErrorActionPreference = 'Stop'
$OutputEncoding = [Text.UTF8Encoding]::new($false)
$root = Split-Path -Parent $PSScriptRoot
$project = "forgeflow-collab-$Environment"
$database = "forgeflow_$Environment"
$containerName = "$project-mysql-1"
$volumeName = "${project}_mysql"
$networkName = "${project}_default"

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) { throw 'Docker is required.' }
if ($env:DOCKER_HOST) { throw 'Unset DOCKER_HOST. Samples require a locally inspected Docker context.' }
if (-not $DockerContext) {
    $DockerContext = & docker context show
    if ($LASTEXITCODE -ne 0 -or -not $DockerContext) { throw 'Could not detect the Docker context.' }
}
$endpoint = & docker context inspect --format '{{(index .Endpoints "docker").Host}}' -- $DockerContext
if ($LASTEXITCODE -ne 0 -or $endpoint -cnotmatch '^unix:///[^\r\n]+$|^npipe:////\./pipe/(docker_engine|dockerDesktopLinuxEngine)$') {
    throw 'Samples require a local Unix socket or Docker Desktop Linux named pipe.'
}

function Read-DockerMetadata([string[]]$Command) {
    $json = & docker --context $DockerContext @Command
    if ($LASTEXITCODE -ne 0 -or -not $json) { throw "Could not inspect the local $project Docker objects." }
    return ($json | ConvertFrom-Json -AsHashtable)
}

function Test-SamePath([string]$Actual, [string]$Expected) {
    if (-not $Actual -or -not [IO.Path]::IsPathFullyQualified($Actual)) { return $false }
    $comparison = if ($IsWindows) { [StringComparison]::OrdinalIgnoreCase } else { [StringComparison]::Ordinal }
    return [string]::Equals([IO.Path]::GetFullPath($Actual), [IO.Path]::GetFullPath($Expected), $comparison)
}

function Test-ComposeFiles([string]$Actual) {
    $files = $Actual -split ','
    if (-not (Test-SamePath $files[0] (Join-Path $root 'compose.yaml'))) { return $false }
    if ($files.Count -eq 1) { return $true }
    return $Environment -eq 'test' -and $files.Count -eq 2 -and
        (Test-SamePath $files[1] (Join-Path $root 'infra/docker/compose.test.yaml'))
}

$container = Read-DockerMetadata @('container', 'inspect', '--format', '{"id":{{json .Id}},"name":{{json .Name}},"image":{{json .Config.Image}},"labels":{{json .Config.Labels}},"mounts":{{json .Mounts}},"ports":{{json .HostConfig.PortBindings}},"network":{{json .HostConfig.NetworkMode}},"networks":{{json .NetworkSettings.Networks}},"health":{{json .State.Health.Status}}}', $containerName)
$labels = $container.labels
$composeEnvironmentFile = $labels['com.docker.compose.project.environment_file']
if ($container.id -cnotmatch '^[0-9a-f]{64}$' -or $container.name -cne "/$containerName" -or
    $container.image -cne 'mysql:8.0.44' -or $container.health -cne 'healthy' -or
    $labels['com.docker.compose.project'] -cne $project -or $labels['com.docker.compose.service'] -cne 'mysql' -or
    $labels['com.docker.compose.container-number'] -cne '1' -or $labels['com.docker.compose.oneoff'] -ine 'false' -or
    -not (Test-SamePath $labels['com.docker.compose.project.working_dir'] $root) -or
    -not (Test-ComposeFiles $labels['com.docker.compose.project.config_files']) -or
    ($composeEnvironmentFile -and -not (Test-SamePath $composeEnvironmentFile (Join-Path $root ".env.$Environment")))) {
    throw "The MySQL container does not match this checkout's $project environment. Start it from this checkout first."
}

$volumeMount = $container.mounts | Select-Object -First 1
if ($container.mounts.Count -ne 1 -or $volumeMount.Type -cne 'volume' -or $volumeMount.Name -cne $volumeName -or
    $volumeMount.Destination -cne '/var/lib/mysql' -or -not $volumeMount.RW -or $container.ports.Count -ne 0 -or
    $container.network -cne $networkName -or $container.networks.Count -ne 1 -or -not $container.networks.Contains($networkName)) {
    throw "The $project MySQL volume, private network or port layout does not match Compose."
}

$volume = Read-DockerMetadata @('volume', 'inspect', '--format', '{"name":{{json .Name}},"labels":{{json .Labels}},"options":{{json .Options}},"driver":{{json .Driver}},"scope":{{json .Scope}}}', $volumeName)
$network = Read-DockerMetadata @('network', 'inspect', '--format', '{"name":{{json .Name}},"labels":{{json .Labels}},"driver":{{json .Driver}},"scope":{{json .Scope}}}', $networkName)
if ($volume.name -cne $volumeName -or $volume.driver -cne 'local' -or $volume.scope -cne 'local' -or $volume.options.Count -ne 0 -or
    $volume.labels['com.docker.compose.project'] -cne $project -or $volume.labels['com.docker.compose.volume'] -cne 'mysql' -or
    $network.name -cne $networkName -or $network.driver -cne 'bridge' -or $network.scope -cne 'local' -or
    $network.labels['com.docker.compose.project'] -cne $project -or $network.labels['com.docker.compose.network'] -cne 'default') {
    throw "The $project MySQL volume or network ownership does not match Compose."
}

$sqlRoot = Join-Path $root 'infra/db'
$checkSql = Get-Content -Raw -LiteralPath (Join-Path $sqlRoot 'team-samples-check.sql')
$reportSql = @'
SELECT JSON_OBJECT(
    'marker', @sample_marker, 'markerCount', @sample_marker_count, 'bootstrap', @sample_bootstrap,
    'foreignTables', @sample_foreign_tables, 'foreignRows', @sample_foreign_rows,
    'orders', @sample_orders, 'customers', @sample_customers, 'mould', @sample_mould,
    'printingPeople', @sample_people, 'printingAssignments', @sample_assignments, 'printingTasks', @sample_tasks,
    'result', @sample_result);
COMMIT;
'@
$sql = if ($VerifyOnly) {
    "START TRANSACTION READ ONLY;`nSET @sample_result = 'verified';`n$checkSql`n$reportSql"
} else {
    $seedSql = Get-Content -Raw -LiteralPath (Join-Path $sqlRoot 'team-samples-seed.sql')
    $beginSql = @'
SET @sample_lock = GET_LOCK(CONCAT('forgeflow.samples:', DATABASE()), 15);
SET TRANSACTION ISOLATION LEVEL SERIALIZABLE;
START TRANSACTION;
'@
    $confirmSql = @'
INSERT INTO sample_fixture_checks VALUES ('expected dataset', @sample_marker_count = 1 AND @sample_marker = 1
    AND @sample_foreign_tables = 0 AND @sample_foreign_rows = 0 AND @sample_orders = 6 AND @sample_customers = 1
    AND @sample_mould = 2 AND @sample_people = 2 AND @sample_assignments = 3 AND @sample_tasks = 4);
'@
    "$beginSql`n$checkSql`n$seedSql`n$checkSql`n$confirmSql`n$reportSql"
}

$mysql = @'
test "$MYSQL_DATABASE" = "$1"
test "$MYSQL_USER" = forgeflow_local
test -n "$MYSQL_PASSWORD"
export MYSQL_PWD="$MYSQL_PASSWORD"
exec mysql --no-defaults --protocol=SOCKET --socket=/var/run/mysqld/mysqld.sock --default-character-set=utf8mb4 --user="$MYSQL_USER" --database="$1" --batch --raw --skip-column-names --binary-mode
'@
$result = $sql | & docker --context $DockerContext exec --interactive --user mysql $container.id sh -ec ($mysql -replace "`r", '') forgeflow-samples $database
if ($LASTEXITCODE -ne 0 -or -not $result) {
    throw "Sample operation refused or failed for $project/$database. No partial fixture transaction is retained."
}

$receipt = $result | ConvertFrom-Json
if ($receipt.bootstrap -ne 1 -or $receipt.markerCount -ne 1 -or $receipt.marker -ne 1 -or $receipt.foreignTables -ne 0 -or $receipt.foreignRows -ne 0 -or
    $receipt.orders -ne 6 -or $receipt.customers -ne 1 -or $receipt.mould -ne 2 -or
    $receipt.printingPeople -ne 2 -or $receipt.printingAssignments -ne 3 -or $receipt.printingTasks -ne 4) {
    throw "The $project/$database database failed sample verification. Check the local fixture state before sharing it."
}

[pscustomobject]@{
    Project = $project
    Database = $database
    Result = $receipt.result
    Orders = $receipt.orders
    Customers = $receipt.customers
    Mould = $receipt.mould
    PrintingPeople = $receipt.printingPeople
    PrintingAssignments = $receipt.printingAssignments
    PrintingTasks = $receipt.printingTasks
}
