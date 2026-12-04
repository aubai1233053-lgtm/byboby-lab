<#
.SYNOPSIS
  Isolated compile / test / screenshot loop for working on one part of Byboby-lab without touching
  Maven's target\ folder (so several people or agents can work in the same tree at once).

.DESCRIPTION
  Compiles the shared foundation plus the packages you name into .build\<Name>\, optionally runs the
  JUnit tests of those packages, and optionally launches the application with only your module(s) to
  render verification screenshots.

.EXAMPLE
  # compile the foundation + the guitar code, run its tests
  .\scripts\dev-check.ps1 -Name guitar -Packages guitar,presets,effects,amplifier,ui/guitar -Tests

.EXAMPLE
  # ...and render screenshots of the workspaces that module contributes (PNG files in .build\guitar\shots)
  .\scripts\dev-check.ps1 -Name guitar -Packages guitar,presets,ui/guitar -Screenshots -Modules com.bybobylab.guitar.GuitarModule

.EXAMPLE
  # everything (same sources Maven compiles)
  .\scripts\dev-check.ps1 -Name all -All -Tests
#>
param(
    [Parameter(Mandatory = $true)][string]$Name,
    [string[]]$Packages = @(),          # folders below src\main\java\com\bybobylab (and src\test\java\com\bybobylab), e.g. guitar, ui/guitar
    [switch]$All,                       # compile every package instead
    [switch]$Tests,                     # run the JUnit tests of the selected packages
    [string]$TestFilter = "",           # optional class-name regex for the tests to run
    [switch]$Screenshots,               # launch the app and render every workspace to .build\<Name>\shots
    [string]$Modules = "",              # module classes to launch with (comma separated); empty = all
    [switch]$Demo,                      # start with -Dbybobylab.demo=true (modules seed sample content)
    [string]$Window = ""                # window size for the screenshots, e.g. 1100x700 (default: the application's own)
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')
# "powershell -File ... -Packages a,b,c" delivers one string: accept both forms
$Packages = @($Packages | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })
$Root = Split-Path -Parent $PSScriptRoot
$Out = Join-Path $Root ".build\$Name"
foreach ($p in $Packages) {
    $main = Join-Path $Root ("src\main\java\com\bybobylab\" + ($p -replace '/', '\'))
    if (-not (Test-Path $main)) { Write-Warning "Package folder not found (skipped): $p" }
}
$Classes = Join-Path $Out 'classes'
$TestClasses = Join-Path $Out 'test-classes'
$Lib = Join-Path $Root '.build\lib'
$JUnit = Join-Path $Root '.tools\junit\junit-platform-console-standalone.jar'

if (-not (Test-Path $Lib) -or @(Get-ChildItem $Lib -Filter *.jar).Count -lt 5) {
    Write-Host "Preparing dependency jars in .build\lib (one-off)..."
    New-Item -ItemType Directory -Force $Lib | Out-Null
    & mvn -q -B dependency:copy-dependencies "-DoutputDirectory=$Lib" -DincludeScope=runtime
    if ($LASTEXITCODE -ne 0) { throw "Could not resolve dependencies" }
}
if (-not (Test-Path $JUnit)) {
    New-Item -ItemType Directory -Force (Split-Path $JUnit) | Out-Null
    & curl.exe -L --fail --silent --show-error -o $JUnit 'https://repo.maven.apache.org/maven2/org/junit/platform/junit-platform-console-standalone/1.14.5/junit-platform-console-standalone-1.14.5.jar'
    if ($LASTEXITCODE -ne 0) { throw "Could not download the JUnit console launcher" }
}

# The foundation every part builds on.
$Foundation = @('app', 'core', 'audio', 'database', 'settings', 'guitar/model', 'ui/controls', 'ui/util', 'ui/shell', 'ui/settings')
$FoundationFiles = @('guitar/RigLibrary.java', 'guitar/RigEditor.java')
$MainRoot = Join-Path $Root 'src\main\java\com\bybobylab'
$TestRoot = Join-Path $Root 'src\test\java\com\bybobylab'

function Get-Sources([string]$base, [string[]]$folders, [switch]$recurse) {
    $files = @()
    foreach ($f in $folders) {
        $dir = Join-Path $base ($f -replace '/', '\')
        if (Test-Path $dir) { $files += Get-ChildItem $dir -Filter *.java -Recurse | ForEach-Object FullName }
    }
    return $files
}

if ($All) {
    $sources = @(Get-ChildItem $MainRoot -Filter *.java -Recurse | ForEach-Object FullName)
    $testSources = @(Get-ChildItem $TestRoot -Filter *.java -Recurse | ForEach-Object FullName)
} else {
    $sources = @(Get-Sources $MainRoot ($Foundation + $Packages))
    $sources += Get-ChildItem (Join-Path $MainRoot 'ui') -Filter *.java | ForEach-Object FullName      # ui\*.java (Workspace, Shell, ...)
    foreach ($f in $FoundationFiles) { $sources += (Join-Path $MainRoot ($f -replace '/', '\')) }
    $testSources = @(Get-Sources $TestRoot (@('testutil') + $Packages))
}
$sources = @($sources | Sort-Object -Unique)

foreach ($d in $Classes, $TestClasses) { if (Test-Path $d) { Remove-Item -Recurse -Force $d }; New-Item -ItemType Directory -Force $d | Out-Null }
$cp = "$Lib\*"
$argFile = Join-Path $Out 'sources.txt'
# javac argument files use forward slashes and quotes
($sources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }) | Set-Content -Encoding ascii $argFile
Write-Host "Compiling $($sources.Count) source files -> $Classes"
& javac -encoding UTF-8 --release 21 -Xlint:all,-serial,-processing,-this-escape -nowarn -d $Classes -cp $cp "@$argFile"
if ($LASTEXITCODE -ne 0) { throw "Compilation failed" }
Copy-Item -Recurse -Force (Join-Path $Root 'src\main\resources\*') $Classes
Write-Host "Compilation OK"

if ($Tests) {
    if ($testSources.Count -eq 0) { Write-Host "No tests found for the selected packages."; }
    else {
        $testArgs = Join-Path $Out 'test-sources.txt'
        ($testSources | ForEach-Object { '"' + ($_ -replace '\\', '/') + '"' }) | Set-Content -Encoding ascii $testArgs
        & javac -encoding UTF-8 --release 21 -nowarn -d $TestClasses -cp "$Classes;$cp;$JUnit" "@$testArgs"
        if ($LASTEXITCODE -ne 0) { throw "Test compilation failed" }
        $testRes = Join-Path $Root 'src\test\resources'
        if (Test-Path $testRes) { Copy-Item -Recurse -Force "$testRes\*" $TestClasses }
        # the JUnit launcher does not expand lib\* itself: list the jars explicitly
        $jars = (Get-ChildItem $Lib -Filter *.jar | ForEach-Object FullName) -join ';'
        $run = @('--enable-native-access=ALL-UNNAMED', "-Dbybobylab.native.dir=$Root\native-audio\build", "-Djava.util.logging.config.file=$Root\src\test\resources\logging.properties",
                 '-jar', $JUnit, 'execute', '--class-path', "$TestClasses;$Classes;$jars", '--scan-class-path', $TestClasses,
                 '--details', 'summary', '--disable-banner', '--fail-if-no-tests')
        if ($TestFilter) { $run += @('--include-classname', $TestFilter) }
        & java @run
        if ($LASTEXITCODE -ne 0) { throw "Tests failed" }
        Write-Host "Tests OK"
    }
}

if ($Screenshots) {
    $shots = Join-Path $Out 'shots'
    $home_ = Join-Path $Out 'home'
    foreach ($d in $shots, $home_) { if (Test-Path $d) { Remove-Item -Recurse -Force $d } }
    $run = @('--enable-native-access=ALL-UNNAMED', "-Dbybobylab.home=$home_", "-Dbybobylab.native.dir=$Root\native-audio\build")
    if ($Demo) { $run += '-Dbybobylab.demo=true' }
    if ($Window) { $run += "-Dbybobylab.window=$Window" }
    $run += @('-cp', "$Classes;$cp", 'com.bybobylab.app.Launcher', "--screenshots=$shots")
    if ($Modules) { $run += "--modules=$Modules" }
    $log = Join-Path $Out 'app.log'
    $p = Start-Process -FilePath java -ArgumentList $run -NoNewWindow -PassThru -RedirectStandardError $log -RedirectStandardOutput (Join-Path $Out 'app.out')
    if (-not $p.WaitForExit(120000)) { $p.Kill(); throw "The application did not finish rendering screenshots (see $log)" }
    Get-Content $log | Where-Object { $_ -match 'SEVERE|Exception|\tat com\.bybobylab' } | Select-Object -First 30
    Write-Host "Screenshots:"; Get-ChildItem $shots -Filter *.png | ForEach-Object { Write-Host "  $($_.FullName)" }
}
