<#
.SYNOPSIS
  Builds Byboby-lab: native audio engine, native tests, Java application, and the runnable dist\ folder.

.DESCRIPTION
  1. Configures and builds native-audio\ (CMake + Ninja + clang) -> bybobylab_audio.dll, bybobylab_tests.exe
  2. Runs the native tests (no audio hardware needed) and refreshes the bundled engine description
  3. Runs `mvn package` (compiles, runs the Java tests, collects the dependency jars)
  4. Assembles dist\app\  (bybobylab.jar, lib\*.jar, bybobylab_audio.dll)

  Run scripts\bootstrap.ps1 once before the first build.

.EXAMPLE
  .\scripts\build.ps1
  .\scripts\build.ps1 -SkipTests
#>
param(
    [switch]$SkipNative,   # reuse the existing native build
    [switch]$SkipTests     # do not run native or Java tests
)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root

foreach ($tool in 'java', 'mvn', 'cmake', 'ninja', 'clang++') {
    if (-not (Get-Command $tool -ErrorAction SilentlyContinue)) {
        throw "'$tool' was not found. Run .\scripts\bootstrap.ps1 first (it downloads a portable toolchain into .tools\)."
    }
}

$NativeBuild = Join-Path $Root 'native-audio\build'
# A CMake build folder only works at the path it was configured in. If the project was copied or moved
# (another folder, another PC), start the native build from scratch instead of failing.
$CMakeCache = Join-Path $NativeBuild 'CMakeCache.txt'
if (-not $SkipNative -and (Test-Path $CMakeCache)) {
    $configured = (Select-String -Path $CMakeCache -Pattern '^CMAKE_HOME_DIRECTORY:INTERNAL=(.*)$' | Select-Object -First 1).Matches.Groups[1].Value
    $expected = (Join-Path $Root 'native-audio') -replace '\\', '/'
    if ($configured -and ($configured.TrimEnd('/') -ine $expected.TrimEnd('/'))) {
        Write-Host "The native build folder was configured for $configured - rebuilding it for this location."
        Remove-Item -Recurse -Force $NativeBuild
    }
}
if (-not $SkipNative) {
    Write-Host "== Native audio engine ==" -ForegroundColor Cyan
    & cmake -S (Join-Path $Root 'native-audio') -B $NativeBuild -G Ninja -DCMAKE_C_COMPILER=clang -DCMAKE_CXX_COMPILER=clang++ -DCMAKE_BUILD_TYPE=Release
    if ($LASTEXITCODE -ne 0) { throw "CMake configuration failed" }
    & cmake --build $NativeBuild
    if ($LASTEXITCODE -ne 0) { throw "Native build failed" }
}
$Dll = Join-Path $NativeBuild 'bybobylab_audio.dll'
$NativeTests = Join-Path $NativeBuild 'bybobylab_tests.exe'
if (-not (Test-Path $Dll)) { throw "bybobylab_audio.dll is missing - build the native engine (omit -SkipNative)" }

if (-not $SkipTests) {
    Write-Host "== Native tests ==" -ForegroundColor Cyan
    & $NativeTests
    if ($LASTEXITCODE -ne 0) { throw "Native tests failed" }
}

# The Java side bundles the engine's own description of its effects, amplifiers and cabinets.
$Description = Join-Path $Root 'src\main\resources\engine\description.json'
$fresh = (& $NativeTests --describe) -join ''
if ($LASTEXITCODE -ne 0 -or -not $fresh.StartsWith('{')) { throw "Could not read the engine description" }
$current = if (Test-Path $Description) { [IO.File]::ReadAllText($Description) } else { '' }
if ($fresh -ne $current) {
    [IO.File]::WriteAllText($Description, $fresh, (New-Object Text.UTF8Encoding($false)))
    Write-Host "Updated engine\description.json"
}

Write-Host "== Java application ==" -ForegroundColor Cyan
# Maven's copy-dependencies only adds jars. Without this, jars of a dependency version that is no longer
# in pom.xml stay in target\lib and end up on the class path of dist\app and of the packaged Byboby-lab.exe.
$TargetLib = Join-Path $Root 'target\lib'
if (Test-Path $TargetLib) { Remove-Item -Recurse -Force $TargetLib }
$mvnArgs = @('-B', '-q', 'package')
if ($SkipTests) { $mvnArgs += '-DskipTests' }
& mvn @mvnArgs
if ($LASTEXITCODE -ne 0) { throw "Maven build failed" }

Write-Host "== Assembling dist\app ==" -ForegroundColor Cyan
$App = Join-Path $Root 'dist\app'
if (Test-Path $App) { Remove-Item -Recurse -Force $App }
New-Item -ItemType Directory -Force (Join-Path $App 'lib') | Out-Null
Copy-Item (Join-Path $Root 'target\bybobylab.jar') $App
Copy-Item (Join-Path $Root 'target\lib\*.jar') (Join-Path $App 'lib')
Copy-Item $Dll $App

Write-Host ""
Write-Host "Build complete." -ForegroundColor Green
Write-Host "  Run now:            .\scripts\run.ps1"
Write-Host "  Standalone program: .\scripts\package.ps1   (creates dist\Byboby-lab\Byboby-lab.exe with its own Java runtime)"
