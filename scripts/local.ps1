param(
    [Parameter(Mandatory = $true, Position = 0)]
    [ValidateSet('install', 'start', 'stop', 'status', 'smoke', 'update')]
    [string]$Action,

    [ValidateSet('dev', 'test')]
    [string]$Environment = 'dev',

    [ValidatePattern('^[a-z0-9]+(-[a-z0-9]+)*$')]
    [string]$TestProjectSuffix,
    [ValidateRange(0,9000)][int]$TestPortOffset = 0
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$project = "forgeflow-collab-$Environment"
if ($TestPortOffset -and !$TestProjectSuffix) { throw 'TestPortOffset requires a dedicated test suffix.' }
if ($TestProjectSuffix) {
    if ($Environment -ne 'test') { throw 'TestProjectSuffix requires the test environment.' }
    $project = "$project-$TestProjectSuffix"
}
$envPath = Join-Path $root ".env.$Environment"
$database = "forgeflow_$Environment"
$composeFiles = @('-f', (Join-Path $root 'compose.yaml'))
$webPort = 48082
$apiPort = 48080
if ($Environment -eq 'test') {
    $composeFiles += @('-f', (Join-Path $root 'infra/docker/compose.test.yaml'))
    $webPort = 49082 + $TestPortOffset
    $apiPort = 49080 + $TestPortOffset
}

function Invoke-LocalCompose {
    & docker compose --project-directory $root --env-file $envPath -p $project @composeFiles @args
    if ($LASTEXITCODE -ne 0) {
        throw "Docker Compose failed (exit $LASTEXITCODE) for $project."
    }
}

function Start-LocalStack {
    # Include database setup and migration, the JVM startup grace period and bounded probe retries.
    Invoke-LocalCompose up -d --build --wait --wait-timeout 780
}

function New-LocalSecret {
    $bytes = New-Object byte[] 32
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $random.GetBytes($bytes)
    } finally {
        $random.Dispose()
    }
    return [BitConverter]::ToString($bytes).Replace('-', '').ToLowerInvariant()
}

if (-not (Get-Command docker -ErrorAction SilentlyContinue)) {
    throw 'Install Docker Desktop or Docker Engine with the Compose v2 plugin.'
}
if ($Action -in @('start', 'update')) {
    & (Join-Path $PSScriptRoot 'local-environment.ps1') -Project $project -Preflight -TestPortOffset $TestPortOffset
}
& docker info --format '{{.OSType}}' | ForEach-Object {
    if ($_ -ne 'linux') { throw 'Switch Docker to Linux containers.' }
}
if ($LASTEXITCODE -ne 0) { throw 'Start Docker before running this script.' }

if (-not (Test-Path -LiteralPath $envPath)) {
    if ($Action -notin @('install', 'start')) {
        throw "Run scripts/local.ps1 install -Environment $Environment first."
    }
    $volumeNames = & docker volume ls --format '{{.Name}}'
    if ($LASTEXITCODE -ne 0) { throw 'Could not list Docker volumes.' }
    if ($volumeNames -contains "${project}_mysql") {
        throw "Existing data volume has no matching .env.$Environment. Recover the original file before restarting."
    }
    $template = @(
        "LOCAL_DB_NAME=$database"
        "LOCAL_MYSQL_ROOT_PASSWORD=$(New-LocalSecret)"
        "LOCAL_DB_PASSWORD=$(New-LocalSecret)"
        "LOCAL_ADMIN_PASSWORD=$((New-LocalSecret).Substring(0, 20))"
        "LOCAL_TOKEN_SECRET=$(New-LocalSecret)"
        "LOCAL_WEB_PORT=$webPort"
        "LOCAL_API_PORT=$apiPort"
    )
    $file = [IO.File]::Open($envPath, [IO.FileMode]::CreateNew)
    try {
        $writer = [IO.StreamWriter]::new($file)
        $writer.WriteLine(($template -join "`n"))
        $writer.Dispose()
    } finally {
        $file.Dispose()
    }
}

$config = @{}
# Optional pass-through keys: consumed by compose or the helper scripts, not validated as secrets here.
$optionalKeys = @('LOCAL_WEB_BIND', 'LOCAL_WEB_HTTPS_PORT', 'FORGEFLOW_COLORING_ADMIN_PASSWORD', 'LOCAL_PLATING_MOBILE_ENABLED', 'LOCAL_PLATING_MOBILE_HOME_ENABLED')
foreach ($line in Get-Content -LiteralPath $envPath) {
    if ($line -match '^(LOCAL_[A-Z_]+)=([A-Za-z0-9_.]+)$') {
        if ($config.ContainsKey($Matches[1])) { throw 'Duplicate local configuration key.' }
        $config[$Matches[1]] = $Matches[2]
    } elseif ($line -match '^([A-Z_]+)=(.+)$' -and $optionalKeys -contains $Matches[1]) {
        if ($config.ContainsKey($Matches[1])) { throw 'Duplicate local configuration key.' }
        $config[$Matches[1]] = $Matches[2]
    } elseif ($line.Trim() -and $line -notmatch '^\s*#') {
        throw "Invalid entry in .env.$Environment."
    }
}
$expected = @{ LOCAL_DB_NAME = $database; LOCAL_WEB_PORT = "$webPort"; LOCAL_API_PORT = "$apiPort" }
$secretKeys = @('LOCAL_MYSQL_ROOT_PASSWORD', 'LOCAL_DB_PASSWORD', 'LOCAL_ADMIN_PASSWORD', 'LOCAL_TOKEN_SECRET')
foreach ($key in @($expected.Keys) + $secretKeys) {
    if ($null -ne [Environment]::GetEnvironmentVariable($key)) {
        throw "Unset the shell variable $key so Compose uses .env.$Environment."
    }
}
$requiredCount = $expected.Count + $secretKeys.Count
$actualRequired = @($config.Keys | Where-Object { $optionalKeys -notcontains $_ }).Count
if ($actualRequired -ne $requiredCount) {
    throw "Unexpected keys in .env.$Environment."
}
if ($config.ContainsKey('LOCAL_PLATING_MOBILE_ENABLED') -and $config.LOCAL_PLATING_MOBILE_ENABLED -cnotin @('true', 'false')) {
    throw 'LOCAL_PLATING_MOBILE_ENABLED must be true or false.'
}
if ($config.ContainsKey('LOCAL_PLATING_MOBILE_HOME_ENABLED') -and $config.LOCAL_PLATING_MOBILE_HOME_ENABLED -cnotin @('true', 'false')) {
    throw 'LOCAL_PLATING_MOBILE_HOME_ENABLED must be true or false.'
}
foreach ($key in $expected.Keys) {
    if ($config[$key] -cne $expected[$key]) { throw "Invalid isolated environment value for $key." }
}
foreach ($key in $secretKeys) {
    # The admin password may be re-chosen to a longer value; it stays hexadecimal.
    $pattern = if ($key -eq 'LOCAL_ADMIN_PASSWORD') { '^[0-9a-f]{20,64}$' } else { '^[0-9a-f]{64}$' }
    if ($config[$key] -cnotmatch $pattern) {
        throw "Invalid local secret format for $key."
    }
}

$webUrl = "http://127.0.0.1:$webPort"
switch ($Action) {
    'install' {
        Invoke-LocalCompose build
        Write-Host "Installed $project. Start it with scripts/local.ps1 start -Environment $Environment."
    }
    'start' {
        Start-LocalStack
        Write-Host "$project is running at $webUrl. Admin username: admin. See LOCAL_ADMIN_PASSWORD in .env.$Environment."
    }
    'stop' { Invoke-LocalCompose stop }
    'status' { Invoke-LocalCompose ps -a }
    'smoke' {
        if ((Invoke-LocalCompose port web 80) -ne "127.0.0.1:$webPort") { throw 'Unexpected loopback web port.' }
        $page = Invoke-WebRequest -UseBasicParsing -Uri $webUrl -TimeoutSec 15
        if ($page.StatusCode -ne 200 -or $page.Content -notmatch 'FORGEFLOW') { throw 'Unexpected web home page.' }
        $api = "$webUrl/prod-api"
        $captcha = Invoke-RestMethod "$api/captchaImage" -TimeoutSec 15
        if ($captcha.code -ne 200 -or $captcha.captchaOnOff -ne $false) {
            throw 'The local captcha endpoint returned an unexpected response.'
        }
        $request = @{
            username = 'admin'
            password = $config.LOCAL_ADMIN_PASSWORD
        } | ConvertTo-Json -Compress
        $login = Invoke-RestMethod "$api/login" -Method Post -Body $request -ContentType 'application/json' -TimeoutSec 15
        if ($login.code -ne 200 -or -not $login.token) { throw 'Local administrator login failed.' }
        $headers = @{ Authorization = "Bearer $($login.token)" }
        $account = Invoke-RestMethod "$api/getInfo" -Headers $headers -TimeoutSec 15
        $routes = Invoke-RestMethod "$api/getRouters" -Headers $headers -TimeoutSec 15
        if ($account.user.userName -ne 'admin' -or $routes.code -ne 200 -or -not $routes.data) {
            throw 'The authenticated user or menu response did not match the bootstrap account.'
        }
        $people = Invoke-RestMethod "$api/mes/printing/people" -Headers $headers -TimeoutSec 15
        if ($people.code -ne 200) { throw 'The printing personnel endpoint failed against the local schema.' }
        Write-Host "Web, API proxy, admin login, menus and printing API passed at $webUrl."
    }
    'update' {
        $changes = & git -C $root status --porcelain
        if ($LASTEXITCODE -ne 0 -or $changes) { throw 'Commit or stash current changes before updating.' }
        & git -C $root pull --ff-only
        if ($LASTEXITCODE -ne 0) { throw 'Git update failed. Resolve the branch or upstream before retrying.' }
        Start-LocalStack
        Write-Host "Updated $project at $webUrl. Local volumes are retained."
    }
}
