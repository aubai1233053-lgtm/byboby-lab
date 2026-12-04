<#
.SYNOPSIS
  Runs every automated test: the native engine tests and the Java (JUnit 5) tests.

.DESCRIPTION
  No audio hardware is needed. With -Devices the native suite additionally opens the real audio
  devices of this computer (default WASAPI output in shared and exclusive mode, DirectSound, and the
  first ASIO driver) for half a second each with the master gain at zero - silent, but real.

.EXAMPLE
  .\scripts\test.ps1
  .\scripts\test.ps1 -Devices
#>
param([switch]$Devices)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')
$Root = Split-Path -Parent $PSScriptRoot
Set-Location $Root
$NativeTests = Join-Path $Root 'native-audio\build\bybobylab_tests.exe'
if (-not (Test-Path $NativeTests)) { throw "Native tests are not built. Run .\scripts\build.ps1 first." }

Write-Host "== Native tests ==" -ForegroundColor Cyan
if ($Devices) { $env:BYBOBYLAB_TEST_DEVICES = '1' } else { Remove-Item Env:BYBOBYLAB_TEST_DEVICES -ErrorAction SilentlyContinue }
& $NativeTests
if ($LASTEXITCODE -ne 0) { throw "Native tests failed" }

Write-Host "== Java tests ==" -ForegroundColor Cyan
& mvn -B test
if ($LASTEXITCODE -ne 0) { throw "Java tests failed" }
Write-Host "All tests passed." -ForegroundColor Green
