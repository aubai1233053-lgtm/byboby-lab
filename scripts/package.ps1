<#
.SYNOPSIS
  Packages Byboby-lab as a self-contained Windows program with jpackage.

.DESCRIPTION
  Creates dist\Byboby-lab\ containing Byboby-lab.exe, the application and a trimmed private Java runtime.
  The folder can be copied to any Windows 11 x64 computer; no Java installation is needed there.

  -Installer additionally builds dist\Byboby-lab-Setup-1.0.0.exe: one file that installs Byboby-lab for the
  current user (no administrator rights) with a Start menu entry and a desktop shortcut. It needs the
  WiX Toolset 3.x, which scripts\bootstrap.ps1 unpacks into .tools\wix.

.EXAMPLE
  .\scripts\build.ps1
  .\scripts\package.ps1 -Installer
  .\dist\Byboby-lab\Byboby-lab.exe
#>
param([switch]$Installer)
$ErrorActionPreference = 'Stop'
. (Join-Path $PSScriptRoot 'env.ps1')
$Root = Split-Path -Parent $PSScriptRoot
$Dist = Join-Path $Root 'dist'
$App = Join-Path $Dist 'app'
if (-not (Test-Path (Join-Path $App 'bybobylab.jar'))) { throw "dist\app is missing. Run .\scripts\build.ps1 first." }
if (-not (Get-Command jpackage -ErrorAction SilentlyContinue)) { throw "jpackage was not found (it is part of the JDK). Run .\scripts\bootstrap.ps1 first." }

# The window icon is drawn by the application itself; ask it for an .ico file.
$Icon = Join-Path $Dist 'bybobylab.ico'
# (started through Start-Process: Windows PowerShell 5.1 would treat Java's log lines on stderr as errors)
$iconRun = Start-Process -FilePath java -ArgumentList @('-cp', "`"$App\bybobylab.jar;$App\lib\*`"", 'com.bybobylab.app.Launcher', "`"--write-icon=$Icon`"") `
    -NoNewWindow -PassThru -Wait -RedirectStandardError (Join-Path $Dist 'icon.log') -RedirectStandardOutput (Join-Path $Dist 'icon.out')
Remove-Item (Join-Path $Dist 'icon.log'), (Join-Path $Dist 'icon.out') -ErrorAction SilentlyContinue
if (-not (Test-Path $Icon)) { Write-Warning "The icon could not be generated; packaging without a custom icon." }

$Image = Join-Path $Dist 'Byboby-lab'
if (Test-Path $Image) { Remove-Item -Recurse -Force $Image }

# Modules of the Java runtime the application and its libraries need (keeps the bundle small).
$Modules = 'java.base,java.desktop,java.sql,java.logging,java.xml,java.naming,java.management,java.prefs,jdk.unsupported,jdk.charsets,jdk.crypto.ec'
$common = @('--name', 'Byboby-lab', '--app-version', '1.0.0', '--vendor', 'Byboby-lab', '--description', 'Guitar effects processor, recording studio and music player',
            '--input', $App, '--main-jar', 'bybobylab.jar', '--main-class', 'com.bybobylab.app.Launcher', '--add-modules', $Modules,
            '--java-options', '--enable-native-access=ALL-UNNAMED', '--java-options', '-Xms128m', '--dest', $Dist)
if (Test-Path $Icon) { $common += @('--icon', $Icon) }

Write-Host "== Creating dist\Byboby-lab (application image) ==" -ForegroundColor Cyan
& jpackage --type app-image @common
if ($LASTEXITCODE -ne 0) { throw "jpackage failed" }
Write-Host "Created $Image\Byboby-lab.exe" -ForegroundColor Green

if ($Installer) {
    Write-Host "== Creating the installer ==" -ForegroundColor Cyan
    if (-not (Get-Command candle.exe -ErrorAction SilentlyContinue)) {
        throw "The WiX Toolset 3.x was not found. Run .\scripts\bootstrap.ps1 (it unpacks WiX into .tools\wix); dist\Byboby-lab remains usable without the installer."
    }
    # jpackage names its result Byboby-lab-1.0.0.exe; keep it apart from the program itself.
    $Setup = Join-Path $Dist 'Byboby-lab-Setup-1.0.0.exe'
    $Built = Join-Path $Dist 'Byboby-lab-1.0.0.exe'
    Remove-Item $Setup, $Built -ErrorAction SilentlyContinue
    # Per-user install: no administrator rights. The upgrade UUID must never change, so that a newer
    # setup program replaces an installed older version instead of installing beside it.
    $setupArgs = @('--type', 'exe', '--app-image', $Image, '--name', 'Byboby-lab', '--app-version', '1.0.0', '--vendor', 'Byboby-lab',
                   '--description', 'Guitar effects processor, recording studio and music player', '--dest', $Dist,
                   '--win-per-user-install', '--win-dir-chooser', '--win-menu', '--win-shortcut',
                   '--win-upgrade-uuid', '5fed9393-a7ec-42f3-ae27-ea620272d7b1')
    if (Test-Path $Icon) { $setupArgs += @('--icon', $Icon) }
    & jpackage @setupArgs
    if ($LASTEXITCODE -ne 0 -or -not (Test-Path $Built)) { throw "The installer could not be built (see the jpackage output above); dist\Byboby-lab remains usable without it." }
    Move-Item $Built $Setup
    Write-Host "Created $Setup" -ForegroundColor Green
}
