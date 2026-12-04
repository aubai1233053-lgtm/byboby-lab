<#
.SYNOPSIS
  Dot-source this file to put the portable Byboby-lab toolchain on PATH for the current PowerShell session:
      . .\scripts\env.ps1
  Tools found in .tools\ take priority; anything missing there falls back to whatever is on PATH.
#>
$BybobyLabRoot  = Split-Path -Parent $PSScriptRoot
$BybobyLabTools = Join-Path $BybobyLabRoot '.tools'

$prepend = @()
if (Test-Path "$BybobyLabTools\jdk\bin\javac.exe") {
    $env:JAVA_HOME = "$BybobyLabTools\jdk"
    $prepend += "$BybobyLabTools\jdk\bin"
}
foreach ($p in "$BybobyLabTools\maven\bin", "$BybobyLabTools\cmake\bin", "$BybobyLabTools\ninja", "$BybobyLabTools\llvm-mingw\bin", "$BybobyLabTools\wix") {
    if (Test-Path $p) { $prepend += $p }
}
foreach ($p in $prepend) {
    if (($env:PATH -split ';') -notcontains $p) { $env:PATH = "$p;$env:PATH" }
}
if (Test-Path "$BybobyLabTools\asiosdk\common\iasiodrv.h") { $env:BYBOBYLAB_ASIO_SDK = "$BybobyLabTools\asiosdk" }
