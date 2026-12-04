<#
.SYNOPSIS
  Writes dist\Byboby-lab-source.zip: the whole project without anything that can be regenerated.

.DESCRIPTION
  Use it to move the project to another computer. Left out (several gigabytes, all recreated by
  scripts\bootstrap.ps1 and scripts\build.ps1):  .tools\  .build\  target\  dist\  native-audio\build\

  On the other computer: unpack, then run bootstrap.ps1 and build.ps1 (see CLAUDE.md, "Setting up on a
  new PC").

.EXAMPLE
  .\scripts\export-source.ps1
#>
$ErrorActionPreference = 'Stop'
$Root = Split-Path -Parent $PSScriptRoot
$Dist = Join-Path $Root 'dist'
$Zip  = Join-Path $Dist 'Byboby-lab-source.zip'
$Skip = @('.tools', '.build', 'target', 'dist', 'native-audio\build')

New-Item -ItemType Directory -Force $Dist | Out-Null
if (Test-Path $Zip) { Remove-Item -Force $Zip }
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem

$files = Get-ChildItem $Root -Recurse -File -Force | Where-Object {
    $rel = $_.FullName.Substring($Root.Length + 1)
    -not ($Skip | Where-Object { $rel -eq $_ -or $rel.StartsWith("$_\", [StringComparison]::OrdinalIgnoreCase) })
}
$archive = [IO.Compression.ZipFile]::Open($Zip, [IO.Compression.ZipArchiveMode]::Create)
try {
    foreach ($f in $files) {
        # one top-level folder, forward slashes: unpacks cleanly everywhere
        $entry = 'Byboby-lab/' + ($f.FullName.Substring($Root.Length + 1) -replace '\\', '/')
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, $f.FullName, $entry, [IO.Compression.CompressionLevel]::Optimal) | Out-Null
    }
} finally {
    $archive.Dispose()
}
Write-Host ("Created {0}  ({1} files, {2:N1} MB)" -f $Zip, $files.Count, ((Get-Item $Zip).Length / 1MB)) -ForegroundColor Green
