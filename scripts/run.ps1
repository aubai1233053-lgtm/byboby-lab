<#
.SYNOPSIS
  Starts Byboby-lab from dist\app (created by scripts\build.ps1).

.DESCRIPTION
  Arguments beginning with -D or -X are passed to the Java runtime, everything else to the application.

.EXAMPLE
  .\scripts\run.ps1
  .\scripts\run.ps1 -Dbybobylab.home=C:\Temp\bybobylab-test      # use a separate data folder
  .\scripts\run.ps1 --screenshots=C:\Temp\shots            # render every workspace to PNG and exit
#>
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')
$Root = Split-Path -Parent $PSScriptRoot
$App = Join-Path $Root 'dist\app'
if (-not (Test-Path (Join-Path $App 'bybobylab.jar'))) { throw "dist\app\bybobylab.jar not found. Run .\scripts\build.ps1 first." }
if (-not (Get-Command java -ErrorAction SilentlyContinue)) { throw "Java was not found. Run .\scripts\bootstrap.ps1 first." }
# PowerShell variable names ignore case: a list called $app would overwrite $App (the folder) above.
$jvmArgs = @('--enable-native-access=ALL-UNNAMED', '-Xms128m')
$appArgs = @()
foreach ($a in $args) { if ($a -like '-D*' -or $a -like '-X*') { $jvmArgs += $a } else { $appArgs += $a } }
& java @jvmArgs '-cp' "$App\bybobylab.jar;$App\lib\*" 'com.bybobylab.app.Launcher' @appArgs
