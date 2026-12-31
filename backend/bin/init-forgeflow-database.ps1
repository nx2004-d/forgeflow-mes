$ErrorActionPreference = "Stop"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectDir = (Resolve-Path (Join-Path $ScriptDir "..")).Path
$BackendJar = Join-Path $ProjectDir "forgeflow-admin\target\forgeflow-admin.jar"
$BootstrapClass = "BOOT-INF/classes/com/forgeflow/tools/DatabaseBootstrapCli.class"

function Find-Tool([string]$Explicit, [string]$Bundled, [string]$Name) {
    if ($Explicit -and (Test-Path $Explicit)) { return $Explicit }
    if (Test-Path $Bundled) { return $Bundled }
    $Command = Get-Command $Name -ErrorAction SilentlyContinue
    if ($Command) { return $Command.Source }
    return $null
}

$Java = Find-Tool $env:FORGEFLOW_JAVA_BIN (Join-Path $HOME ".local\devtools\jdk-8\bin\java.exe") "java"
$Jar = Find-Tool $env:FORGEFLOW_JAR_BIN (Join-Path $HOME ".local\devtools\jdk-8\bin\jar.exe") "jar"
$Maven = Find-Tool $env:FORGEFLOW_MAVEN_BIN (Join-Path $HOME ".local\devtools\maven\bin\mvn.cmd") "mvn"

if (-not $Java) { throw "Java was not found. Install JDK 8 or set FORGEFLOW_JAVA_BIN." }

$NeedsBuild = -not (Test-Path $BackendJar)
if (-not $NeedsBuild -and $Jar) {
    $JarEntries = & $Jar tf $BackendJar
    $NeedsBuild = -not ($JarEntries -contains $BootstrapClass)
}

if ($NeedsBuild) {
    if (-not $Maven) { throw "Maven was not found. Install Maven or set FORGEFLOW_MAVEN_BIN." }
    Write-Host "Building FORGEFLOW backend tools..."
    Push-Location $ProjectDir
    try {
        & $Maven clean package -DskipTests
        if ($LASTEXITCODE -ne 0) { throw "Maven build failed with exit code $LASTEXITCODE." }
    }
    finally {
        Pop-Location
    }
}

Push-Location $ProjectDir
try {
    & $Java "-Dloader.main=com.forgeflow.tools.DatabaseBootstrapCli" `
        -cp $BackendJar `
        org.springframework.boot.loader.PropertiesLauncher `
        @args
    exit $LASTEXITCODE
}
finally {
    Pop-Location
}
