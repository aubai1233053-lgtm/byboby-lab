<#
.SYNOPSIS
  Downloads the portable Byboby-lab build toolchain into .tools\ (no admin rights, nothing installed system-wide).

.DESCRIPTION
  Fetches:  Temurin JDK 21, Apache Maven, CMake, Ninja, LLVM-MinGW (clang C++ compiler),
            and the single-file native libraries vendored under native-audio\third_party.
  Optional: Steinberg ASIO SDK (GPLv3 / proprietary dual licence) - needed only for the ASIO backend.
            WiX Toolset 3.14 binaries - needed only for the setup program (package.ps1 -Installer).

  Re-running is safe: anything already present is skipped. Delete .tools\ to start over.
#>
param(
    [switch]$SkipAsio,
    [switch]$SkipWix
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'

$Root  = Split-Path -Parent $PSScriptRoot
$Tools = Join-Path $Root '.tools'
$Cache = Join-Path $Tools '_downloads'
$Third = Join-Path $Root 'native-audio\third_party'
New-Item -ItemType Directory -Force $Tools, $Cache, $Third | Out-Null

# ---- pinned versions -------------------------------------------------------------------------
$JdkUrl    = 'https://github.com/adoptium/temurin21-binaries/releases/download/jdk-21.0.13.1%2B2/OpenJDK21U-jdk_x64_windows_hotspot_21.0.13.1_2.zip'
$MavenVer  = '3.9.16'
$MavenUrl  = "https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/$MavenVer/apache-maven-$MavenVer-bin.zip"
$CMakeUrl  = 'https://github.com/Kitware/CMake/releases/download/v4.5.1/cmake-4.5.1-windows-x86_64.zip'
$NinjaUrl  = 'https://github.com/ninja-build/ninja/releases/download/v1.13.2/ninja-win.zip'
$LlvmUrl   = 'https://github.com/mstorsjo/llvm-mingw/releases/download/20261117/llvm-mingw-20261117-ucrt-x86_64.zip'
$MiniaudioTag = '0.11.26'
$JsonUrl   = 'https://github.com/nlohmann/json/releases/download/v3.12.0/json.hpp'
$AsioUrl   = 'https://www.steinberg.net/asiosdk'
# VST3 SDK (MIT licence since 3.8): only the interface headers and the hosting helpers are used, for running
# VST3 plugins (TH-U, AmpliTube, ...) inside the guitar rig. Three parts of the SDK, at the same tag.
$Vst3Tag   = 'v3.8.1_build_84'
$Vst3Parts = [ordered]@{ 'pluginterfaces' = 'vst3_pluginterfaces'; 'base' = 'vst3_base'; 'public.sdk' = 'vst3_public_sdk' }
$WixUrl    = 'https://github.com/wixtoolset/wix3/releases/download/wix3141rtm/wix314-binaries.zip'

function Get-File([string]$Url, [string]$Dest) {
    if (Test-Path $Dest) { return }
    Write-Host "  downloading $(Split-Path -Leaf $Dest)"
    $tmp = "$Dest.part"
    & curl.exe -L --fail --silent --show-error --retry 3 -o $tmp $Url
    if ($LASTEXITCODE -ne 0) { throw "Download failed: $Url" }
    Move-Item -Force $tmp $Dest
}

# Downloads a zip and unpacks it so that $Tools\$Name is the archive's single top-level folder.
function Install-Zip([string]$Name, [string]$Url, [string]$Probe) {
    $target = Join-Path $Tools $Name
    if (Test-Path (Join-Path $target $Probe)) { Write-Host "[ok]  $Name"; return }
    Write-Host "[get] $Name"
    $zip = Join-Path $Cache "$Name.zip"
    Get-File $Url $zip
    $stage = Join-Path $Tools "_stage_$Name"
    if (Test-Path $stage) { Remove-Item -Recurse -Force $stage }
    New-Item -ItemType Directory -Force $stage | Out-Null
    & tar.exe -xf $zip -C $stage
    if ($LASTEXITCODE -ne 0) { throw "Extraction failed: $zip" }
    $inner = @(Get-ChildItem $stage)
    if (Test-Path $target) { Remove-Item -Recurse -Force $target }
    if ($inner.Count -eq 1 -and $inner[0].PSIsContainer) {
        Move-Item $inner[0].FullName $target
        Remove-Item -Recurse -Force $stage
    } else {
        Move-Item $stage $target
    }
    if (-not (Test-Path (Join-Path $target $Probe))) { throw "$Name did not unpack as expected (missing $Probe)" }
}

Install-Zip 'jdk'        $JdkUrl   'bin\javac.exe'
Install-Zip 'maven'      $MavenUrl 'bin\mvn.cmd'
Install-Zip 'cmake'      $CMakeUrl 'bin\cmake.exe'
Install-Zip 'ninja'      $NinjaUrl 'ninja.exe'
Install-Zip 'llvm-mingw' $LlvmUrl  'bin\clang++.exe'

Write-Host "[get] native single-file libraries"
Get-File "https://raw.githubusercontent.com/mackron/miniaudio/$MiniaudioTag/miniaudio.h"          (Join-Path $Third 'miniaudio.h')
Get-File "https://raw.githubusercontent.com/mackron/miniaudio/$MiniaudioTag/extras/stb_vorbis.c"  (Join-Path $Third 'stb_vorbis.c')
Get-File $JsonUrl (Join-Path $Third 'json.hpp')

$vst3Dir = Join-Path $Tools 'vst3sdk'
if (Test-Path (Join-Path $vst3Dir 'public.sdk\source\vst\hosting\module.h')) {
    Write-Host "[ok]  vst3sdk"
} else {
    try {
        New-Item -ItemType Directory -Force $vst3Dir | Out-Null
        foreach ($part in $Vst3Parts.Keys) {
            Install-Zip "vst3_$part" "https://github.com/steinbergmedia/$($Vst3Parts[$part])/archive/refs/tags/$Vst3Tag.zip" 'LICENSE.txt'
            $target = Join-Path $vst3Dir $part
            if (Test-Path $target) { Remove-Item -Recurse -Force $target }
            Move-Item (Join-Path $Tools "vst3_$part") $target
        }
        Write-Host "      VST3 SDK $Vst3Tag (MIT licence) - plugin hosting enabled."
    } catch {
        Write-Warning "The VST3 SDK could not be downloaded ($($_.Exception.Message)). Byboby-lab will build without plugin hosting."
    }
}

if (-not $SkipAsio) {
    $asioDir = Join-Path $Tools 'asiosdk'
    if (Test-Path (Join-Path $asioDir 'common\iasiodrv.h')) {
        Write-Host "[ok]  asiosdk"
    } else {
        try {
            Install-Zip 'asiosdk' $AsioUrl 'common\iasiodrv.h'
            Write-Host "      ASIO SDK is dual licensed (Steinberg proprietary / GPLv3). See docs\AUDIO_DRIVERS.md."
        } catch {
            Write-Warning "ASIO SDK could not be downloaded ($($_.Exception.Message)). Byboby-lab will build with WASAPI/DirectSound only."
        }
    }
}

# Optional: only "package.ps1 -Installer" (the single-file setup program) needs the WiX Toolset 3.x.
if (-not $SkipWix) {
    try {
        Install-Zip 'wix' $WixUrl 'candle.exe'
    } catch {
        Write-Warning "The WiX Toolset could not be downloaded ($($_.Exception.Message)). Everything except 'package.ps1 -Installer' works without it."
    }
}

Write-Host ""
Write-Host "Toolchain ready in $Tools"
Write-Host "Next: .\scripts\build.ps1"
