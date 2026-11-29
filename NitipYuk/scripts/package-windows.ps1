param(
    [string]$OutputDirectory
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$projectRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$allowedOutputRoot = [IO.Path]::GetFullPath((Join-Path $projectRoot 'dist\wp-11'))
$runId = Get-Date -Format 'yyyyMMdd-HHmmss'

if ([string]::IsNullOrWhiteSpace($OutputDirectory)) {
    $OutputDirectory = Join-Path $allowedOutputRoot $runId
}
$outputRoot = [IO.Path]::GetFullPath($OutputDirectory)
$allowedPrefix = $allowedOutputRoot.TrimEnd('\') + '\'
if (-not $outputRoot.StartsWith($allowedPrefix, [StringComparison]::OrdinalIgnoreCase)) {
    throw "Output must stay under $allowedOutputRoot"
}
if (Test-Path -LiteralPath $outputRoot) {
    if (@(Get-ChildItem -LiteralPath $outputRoot -Force).Count -ne 0) {
        throw "Refusing to overwrite a non-empty output directory: $outputRoot"
    }
} else {
    New-Item -ItemType Directory -Path $outputRoot -Force | Out-Null
}

if ($env:OS -ne 'Windows_NT') {
    throw 'WP-11 application images must be built on Windows.'
}
if ([string]::IsNullOrWhiteSpace($env:JAVA_HOME)) {
    throw 'Set JAVA_HOME to a JDK 21 installation before packaging.'
}

$jdkRoot = (Resolve-Path $env:JAVA_HOME).Path
$java = Join-Path $jdkRoot 'bin\java.exe'
$jlink = Join-Path $jdkRoot 'bin\jlink.exe'
$jpackage = Join-Path $jdkRoot 'bin\jpackage.exe'
$maven = Join-Path $projectRoot 'mvnw.cmd'
foreach ($required in @($java, $jlink, $jpackage, $maven)) {
    if (-not (Test-Path -LiteralPath $required -PathType Leaf)) {
        throw "Required packaging tool not found: $required"
    }
}

$release = Get-Content (Join-Path $jdkRoot 'release') -Raw
if ($release -notmatch 'JAVA_VERSION="21\.') {
    throw "JDK 21 is required; installed runtime reports: $($release -split "`n" | Where-Object { $_ -like 'JAVA_VERSION=*' })"
}

$pom = [xml](Get-Content (Join-Path $projectRoot 'pom.xml') -Raw)
$ns = [Xml.XmlNamespaceManager]::new($pom.NameTable)
$ns.AddNamespace('m', $pom.DocumentElement.NamespaceURI)
$projectVersion = $pom.SelectSingleNode('/m:project/m:version', $ns).InnerText
$javafxVersion = $pom.SelectSingleNode('/m:project/m:properties/m:javafx.version', $ns).InnerText
$sqliteVersion = $pom.SelectSingleNode('/m:project/m:properties/m:sqlite-jdbc.version', $ns).InnerText
$gsonVersion = $pom.SelectSingleNode('/m:project/m:properties/m:gson.version', $ns).InnerText
$mavenRepository = Join-Path $env:USERPROFILE '.m2\repository'

function Resolve-RequiredFile([string]$Path) {
    if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) {
        throw "Required build artifact is missing: $Path"
    }
    return (Resolve-Path -LiteralPath $Path).Path
}

function Invoke-Logged([string]$Executable, [string[]]$Arguments, [string]$LogPath) {
    Add-Content -LiteralPath $LogPath -Value ("`r`n> " + $Executable + ' ' + ($Arguments -join ' '))
    & $Executable @Arguments 2>&1 | Tee-Object -FilePath $LogPath -Append
    if ($LASTEXITCODE -ne 0) {
        throw "Command failed with exit code ${LASTEXITCODE}: $Executable"
    }
}

$log = Join-Path $outputRoot 'package.log'
$imageDestination = Join-Path $outputRoot 'images'
$stage = Join-Path $outputRoot 'staging'
$tempPackageRoot = Join-Path $env:TEMP "nitipyuk-wp11-$runId"
$tempImageDestination = Join-Path $tempPackageRoot 'images'
$serverInput = Join-Path $stage 'server-input'
$clientInput = Join-Path $stage 'client-input'
$serverRuntime = Join-Path $stage 'server-runtime'
$clientRuntime = Join-Path $stage 'client-runtime'
$clientFxModules = Join-Path $stage 'javafx-modules'
$buildMarker = Join-Path $stage 'WP11_BUILD_TEMP.txt'

if (Test-Path -LiteralPath $tempPackageRoot) {
    throw "Refusing to overwrite temporary packaging output: $tempPackageRoot"
}
New-Item -ItemType Directory -Path $imageDestination,$stage,$serverInput,$clientInput,$clientFxModules,$tempImageDestination | Out-Null
Set-Content -LiteralPath $buildMarker -Value 'Temporary packaging files owned by scripts/package-windows.ps1.'
$tempMarker = Join-Path $tempPackageRoot 'WP11_TEMP_OUTPUT.txt'
Set-Content -LiteralPath $tempMarker -Value 'Temporary jpackage output owned by scripts/package-windows.ps1.'

try {
    Push-Location $projectRoot
    try {
        Invoke-Logged $maven @('-o','-B','-ntp','-DskipTests','package') $log
    } finally {
        Pop-Location
    }

    $clientJar = Resolve-RequiredFile (Join-Path $projectRoot "client\target\client-$projectVersion.jar")
    $serverJar = Resolve-RequiredFile (Join-Path $projectRoot "server\target\server-$projectVersion.jar")
    $sharedJar = Resolve-RequiredFile (Join-Path $projectRoot "shared\target\shared-$projectVersion.jar")
    $gsonJar = Resolve-RequiredFile (Join-Path $mavenRepository "com\google\code\gson\gson\$gsonVersion\gson-$gsonVersion.jar")
    $sqliteJar = Resolve-RequiredFile (Join-Path $mavenRepository "org\xerial\sqlite-jdbc\$sqliteVersion\sqlite-jdbc-$sqliteVersion.jar")

    Copy-Item -LiteralPath $clientJar -Destination (Join-Path $clientInput 'client.jar')
    Copy-Item -LiteralPath $sharedJar -Destination (Join-Path $clientInput 'shared.jar')
    Copy-Item -LiteralPath $gsonJar -Destination (Join-Path $clientInput 'gson.jar')
    Copy-Item -LiteralPath $serverJar -Destination (Join-Path $serverInput 'server.jar')
    Copy-Item -LiteralPath $sharedJar -Destination (Join-Path $serverInput 'shared.jar')
    Copy-Item -LiteralPath $gsonJar -Destination (Join-Path $serverInput 'gson.jar')
    Copy-Item -LiteralPath $sqliteJar -Destination (Join-Path $serverInput 'sqlite-jdbc.jar')

    $javafxPaths = [Collections.Generic.List[string]]::new()
    foreach ($artifact in @('javafx-base','javafx-graphics','javafx-controls','javafx-fxml')) {
        $javafxJar = Resolve-RequiredFile (Join-Path $mavenRepository "org\openjfx\$artifact\$javafxVersion\$artifact-$javafxVersion-win.jar")
        Copy-Item -LiteralPath $javafxJar -Destination $clientFxModules
        $javafxPaths.Add((Join-Path $clientFxModules (Split-Path $javafxJar -Leaf)))
    }

    $jmods = Join-Path $jdkRoot 'jmods'
    if (-not (Test-Path -LiteralPath $jmods -PathType Container)) {
        throw "JDK module archive directory not found: $jmods"
    }
    $jlinkArgs = @('--module-path', (($jmods) + ';' + ($javafxPaths -join ';')), '--add-modules', 'java.se,javafx.controls,javafx.fxml', '--strip-debug', '--no-header-files', '--no-man-pages', '--compress=zip-6', '--output', $clientRuntime)
    Invoke-Logged $jlink $jlinkArgs $log
    $jlinkArgs = @('--module-path', $jmods, '--add-modules', 'java.se', '--strip-debug', '--no-header-files', '--no-man-pages', '--compress=zip-6', '--output', $serverRuntime)
    Invoke-Logged $jlink $jlinkArgs $log

    $clientArgs = @('--type','app-image','--name','NitipYukClient','--dest',$tempImageDestination,'--input',$clientInput,'--main-jar','client.jar','--main-class','id.nitipyuk.client.ui.auth.AuthenticationApplication','--runtime-image',$clientRuntime,'--java-options','--add-modules=javafx.controls,javafx.fxml')
    Invoke-Logged $jpackage $clientArgs $log
    $serverArgs = @('--type','app-image','--name','NitipYukServer','--dest',$tempImageDestination,'--input',$serverInput,'--main-jar','server.jar','--main-class','id.nitipyuk.server.AuthenticationServerApplication','--runtime-image',$serverRuntime,'--win-console')
    Invoke-Logged $jpackage $serverArgs $log

    Copy-Item -LiteralPath (Join-Path $tempImageDestination 'NitipYukClient') -Destination $imageDestination -Recurse
    Copy-Item -LiteralPath (Join-Path $tempImageDestination 'NitipYukServer') -Destination $imageDestination -Recurse
    $clientExe = Resolve-RequiredFile (Join-Path $imageDestination 'NitipYukClient\NitipYukClient.exe')
    $serverExe = Resolve-RequiredFile (Join-Path $imageDestination 'NitipYukServer\NitipYukServer.exe')
    $clientBundledJava = Resolve-RequiredFile (Join-Path $imageDestination 'NitipYukClient\runtime\bin\java.exe')
    $serverBundledJava = Resolve-RequiredFile (Join-Path $imageDestination 'NitipYukServer\runtime\bin\java.exe')
    $manifest = @(
        'NitipYuk WP-11 Windows application images',
        "Built at: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss K')",
        "Host: $([Environment]::OSVersion.VersionString) $env:PROCESSOR_ARCHITECTURE",
        "Build JDK: $((Get-Content (Join-Path $jdkRoot 'release') | Where-Object { $_ -like 'JAVA_VERSION=*' }) -join '')",
        "JavaFX modules: $javafxVersion (Windows x64 Maven artifacts)",
        "Application version: $projectVersion",
        "Client launcher SHA-256: $((Get-FileHash -Algorithm SHA256 -LiteralPath $clientExe).Hash)",
        "Server launcher SHA-256: $((Get-FileHash -Algorithm SHA256 -LiteralPath $serverExe).Hash)",
        "Bundled client runtime: $((Get-Content (Join-Path (Split-Path $clientBundledJava -Parent | Split-Path -Parent) 'release') | Where-Object { $_ -like 'JAVA_VERSION=*' }) -join '')",
        "Bundled server runtime: $((Get-Content (Join-Path (Split-Path $serverBundledJava -Parent | Split-Path -Parent) 'release') | Where-Object { $_ -like 'JAVA_VERSION=*' }) -join '')",
        'Images: images/NitipYukClient/ and images/NitipYukServer/',
        'Server default bind is loopback; pass explicit private IPv4 only for an approved LAN test.',
        'Clean-device, LAN latency/discovery, and usability gates are not assessed by this local build.'
    )
    Set-Content -LiteralPath (Join-Path $outputRoot 'manifest.txt') -Value $manifest

    $resolvedTemp = (Resolve-Path -LiteralPath $tempPackageRoot).Path
    $resolvedTempRoot = (Resolve-Path -LiteralPath $env:TEMP).Path
    if (-not $resolvedTemp.StartsWith($resolvedTempRoot.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase) -or (Get-Content -LiteralPath $tempMarker -Raw).Trim() -ne 'Temporary jpackage output owned by scripts/package-windows.ps1.') {
        throw "Refusing to remove temporary package output outside the verified temporary directory: $resolvedTemp"
    }
    Remove-Item -LiteralPath $resolvedTemp -Recurse -Force

    $resolvedStage = (Resolve-Path -LiteralPath $stage).Path
    $resolvedOutput = (Resolve-Path -LiteralPath $outputRoot).Path
    $expectedStage = [IO.Path]::GetFullPath($stage)
    if ($resolvedStage -ne $expectedStage -or -not $resolvedStage.StartsWith($resolvedOutput.TrimEnd('\') + '\', [StringComparison]::OrdinalIgnoreCase) -or (Get-Content -LiteralPath $buildMarker -Raw).Trim() -ne 'Temporary packaging files owned by scripts/package-windows.ps1.') {
        throw "Refusing to remove staging directory outside the verified packaging workspace: $resolvedStage"
    }
    Remove-Item -LiteralPath $resolvedStage -Recurse -Force

    Write-Output "Client image: $(Join-Path $imageDestination 'NitipYukClient\NitipYukClient.exe')"
    Write-Output "Server image: $(Join-Path $imageDestination 'NitipYukServer\NitipYukServer.exe')"
    Write-Output "Manifest: $(Join-Path $outputRoot 'manifest.txt')"
    Write-Output "Build log: $log"
} catch {
    Write-Error "Packaging stopped. Staging files are preserved for diagnosis under $stage. $($_.Exception.Message)"
    throw
}
