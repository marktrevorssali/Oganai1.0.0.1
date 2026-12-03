[CmdletBinding()]
param([switch]$Installer,[switch]$TestOnly,[switch]$Run,[switch]$NoPause)
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if ($env:OS -ne 'Windows_NT' -or -not [Environment]::Is64BitOperatingSystem) { throw 'Windows 10/11 64-bit is required for this build script.' }
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$tools = Join-Path $PSScriptRoot '.tools'
$ready = Join-Path $PSScriptRoot 'ready'
$dist = Join-Path $PSScriptRoot 'dist'
$work = Join-Path $PSScriptRoot 'target'
New-Item -ItemType Directory -Force -Path $tools,$ready,$dist,$work | Out-Null
function Invoke-Native([string]$Exe, [string[]]$Arguments) {
    & $Exe @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Exe failed with exit code $LASTEXITCODE" }
}
function Test-Jdk([string]$Home) {
    if (-not $Home -or -not (Test-Path -LiteralPath (Join-Path $Home 'bin\javac.exe')) -or -not (Test-Path -LiteralPath (Join-Path $Home 'bin\jpackage.exe'))) { return $false }
    $v = (& (Join-Path $Home 'bin\javac.exe') -version 2>&1 | Out-String)
    if ($v -notmatch 'javac\s+(\d+)') { return $false }; if ([int]$Matches[1] -lt 21) { return $false }
    if (-not (Test-Path -LiteralPath (Join-Path $Home 'release'))) { return $false }
    $release = Get-Content -LiteralPath (Join-Path $Home 'release') -Raw
    return ($release -match 'OS_ARCH="(x86_64|amd64)"')
}
function Get-Jdk {
    $candidates = @($env:JAVA_HOME, (Join-Path $tools 'jdk'))
    $cmd = Get-Command javac.exe -ErrorAction SilentlyContinue
    if ($cmd) { $candidates += (Split-Path (Split-Path $cmd.Source -Parent) -Parent) }
    foreach ($candidate in $candidates) { if (Test-Jdk $candidate) { return $candidate } }
    Write-Host 'Downloading Eclipse Temurin 21 JDK (Windows x64) from the official Adoptium API...'
    $metadata = Invoke-RestMethod -Uri 'https://api.adoptium.net/v3/assets/latest/21/hotspot?architecture=x64&image_type=jdk&os=windows&vendor=eclipse' -UseBasicParsing
    $pkg = @($metadata)[0].binary.package
    if (-not $pkg.link -or -not $pkg.checksum) { throw 'Adoptium did not return a download link and checksum.' }
    $archive = Join-Path $tools 'temurin21.zip'
    $unpack = Join-Path $tools 'unpack'
    Invoke-WebRequest -Uri $pkg.link -OutFile $archive -UseBasicParsing
    if ((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant() -ne $pkg.checksum.ToLowerInvariant()) { throw 'JDK download failed SHA-256 verification.' }
    if (Test-Path -LiteralPath $unpack) { Remove-Item -LiteralPath $unpack -Recurse -Force }
    Expand-Archive -LiteralPath $archive -DestinationPath $unpack -Force
    $found = Get-ChildItem -LiteralPath $unpack -Directory | Where-Object { Test-Jdk $_.FullName } | Select-Object -First 1
    if (-not $found) { throw 'A valid x64 JDK was not found in the archive.' }
    $home = Join-Path $tools 'jdk'
    if (Test-Path -LiteralPath $home) { Remove-Item -LiteralPath $home -Recurse -Force }
    Move-Item -LiteralPath $found.FullName -Destination $home
    Remove-Item -LiteralPath $archive,$unpack -Recurse -Force
    return $home
}
$jdk = Get-Jdk
$java = Join-Path $jdk 'bin\java.exe'
$javac = Join-Path $jdk 'bin\javac.exe'
$jar = Join-Path $jdk 'bin\jar.exe'
$jpackage = Join-Path $jdk 'bin\jpackage.exe'
Write-Host "Using JDK: $jdk"
if ($Run -and (Test-Path -LiteralPath (Join-Path $ready 'Oganai.jar'))) {
    Start-Process -FilePath (Join-Path $jdk 'bin\javaw.exe') -ArgumentList @('-jar', ('"' + (Join-Path $ready 'Oganai.jar') + '"'))
    exit 0
}
$classes = Join-Path $work 'classes'; $tests = Join-Path $work 'tests'
foreach ($d in @($classes,$tests)) { if (Test-Path -LiteralPath $d) { Remove-Item -LiteralPath $d -Recurse -Force }; New-Item -ItemType Directory -Path $d | Out-Null }
$mainSources = @('oganai-core','oganai-cli','oganai-ui') | ForEach-Object { Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot "$_\src\main\java") -Filter '*.java' -Recurse | ForEach-Object { $_.FullName } }
$testSources = Get-ChildItem -LiteralPath (Join-Path $PSScriptRoot 'oganai-core\src\test\java') -Filter '*.java' -Recurse | ForEach-Object { $_.FullName }
Invoke-Native $javac (@('--release','21','-encoding','UTF-8','-d',$classes) + $mainSources)
Invoke-Native $javac (@('--release','21','-encoding','UTF-8','-cp',$classes,'-d',$tests) + $testSources)
Invoke-Native $java @('-cp', "$classes;$tests",'org.oganai.core.EngineTests')
if ($TestOnly) { Write-Host 'All engine tests passed.'; exit 0 }
Invoke-Native $jar @('--create','--file',(Join-Path $ready 'Oganai.jar'),'--main-class','org.oganai.ui.Launcher','-C',$classes,'.')
if ($Run) { Start-Process -FilePath (Join-Path $jdk 'bin\javaw.exe') -ArgumentList @('-jar', ('"' + (Join-Path $ready 'Oganai.jar') + '"')); exit 0 }
$stage = Join-Path $work 'package-input'
if (Test-Path -LiteralPath $stage) { Remove-Item -LiteralPath $stage -Recurse -Force }
New-Item -ItemType Directory -Path $stage | Out-Null
Copy-Item -LiteralPath (Join-Path $ready 'Oganai.jar') -Destination $stage
$image = Join-Path $dist 'Oganai'
if (Test-Path -LiteralPath $image) { Remove-Item -LiteralPath $image -Recurse -Force }
$launcher = 'oganai-cli=' + (Join-Path $PSScriptRoot 'packaging\cli.properties')
Invoke-Native $jpackage @('--type','app-image','--name','Oganai','--app-version','1.0.1','--vendor','Oganai','--description','Safe local file organizer','--input',$stage,'--dest',$dist,'--main-jar','Oganai.jar','--main-class','org.oganai.ui.Launcher','--add-modules','java.desktop,java.logging','--icon',(Join-Path $PSScriptRoot 'packaging\oganai.ico'),'--add-launcher',$launcher)
if (-not (Test-Path -LiteralPath (Join-Path $image 'Oganai.exe')) -or -not (Test-Path -LiteralPath (Join-Path $image 'oganai-cli.exe'))) { throw 'Expected Windows launchers are missing.' }
Invoke-Native (Join-Path $image 'oganai-cli.exe') @('--help')
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'README.md') -Destination (Join-Path $image 'README.md')
Copy-Item -LiteralPath (Join-Path $PSScriptRoot 'THIRD-PARTY.txt') -Destination (Join-Path $image 'THIRD-PARTY.txt')
Add-Type -AssemblyName System.IO.Compression.FileSystem
$zip = Join-Path $dist 'Oganai-1.0.1-portable.zip'
if (Test-Path -LiteralPath $zip) { Remove-Item -LiteralPath $zip -Force }
[IO.Compression.ZipFile]::CreateFromDirectory($image,$zip,[IO.Compression.CompressionLevel]::Optimal,$true)
if ($Installer) {
    $wix = Get-Command candle.exe -ErrorAction SilentlyContinue
    if (-not $wix -and ${env:ProgramFiles(x86)}) { $wixDir = Join-Path ${env:ProgramFiles(x86)} 'WiX Toolset v3.14\bin'; if (Test-Path -LiteralPath (Join-Path $wixDir 'candle.exe')) { $env:Path = "$wixDir;$env:Path" } }
    if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue) -or -not (Get-Command light.exe -ErrorAction SilentlyContinue)) { throw 'Install WiX Toolset 3.14 and add its bin directory to PATH, then rerun build.bat -Installer.' }
    $installerDir = Join-Path $dist 'installer'; New-Item -ItemType Directory -Force -Path $installerDir | Out-Null
    Invoke-Native $jpackage @('--type','exe','--name','Oganai','--app-version','1.0.1','--vendor','Oganai','--app-image',$image,'--dest',$installerDir,'--win-per-user-install','--win-menu','--win-menu-group','Oganai','--win-shortcut','--win-dir-chooser','--win-upgrade-uuid','b1d23963-81d8-4ca0-8878-fad67ce03675')
}
Write-Host "Build successful: $image\Oganai.exe and $zip"
