<#
.SYNOPSIS
  Explicitly fetch and verify the official Sherpa-ONNX Android AAR.
  Never downloads speech weights — models are runtime downloads, per pack.

.DESCRIPTION
  Pins sherpa-onnx v1.13.8 (the release HumType ships): exact size +
  SHA-256 verified while streaming to a temp file, then atomically moved
  into engine-sherpa/libs/. Run this once after cloning, before building:
      .\scripts\fetch-sherpa.ps1
  The AAR is git-ignored (see .gitignore); the pin below is the contract.

  NEVER add regular onnxruntime-android alongside this AAR: Sherpa already
  ships libonnxruntime.so per ABI; a second copy collides.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"

$Url  = "https://github.com/k2-fsa/sherpa-onnx/releases/download/v1.13.8/sherpa-onnx-1.13.8.aar"
$Size = 50129134
$Sha  = "633c24321e06b1fe79feafa03ea16cbc0f8a286641e2da3559bac91bdb13bd96"

$root = Join-Path $PSScriptRoot "..\engine-sherpa\libs"
New-Item -ItemType Directory -Path $root -Force | Out-Null
$target = Join-Path $root "sherpa-onnx-1.13.8.aar"

if (Test-Path $target) {
    $item = Get-Item $target
    $hash = (Get-FileHash $target -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($item.Length -eq $Size -and $hash -eq $Sha) {
        Write-Host "Pinned Sherpa runtime already verified: $target"
        exit 0
    }
    throw "Existing runtime differs from the pin (size/hash); refusing to overwrite: $target"
}

$tmp = Join-Path $root (".runtime-" + [guid]::NewGuid().ToString("N") + ".tmp")
try {
    Invoke-WebRequest -Uri $Url -OutFile $tmp -MaximumRedirection 5
    $item = Get-Item $tmp
    $hash = (Get-FileHash $tmp -Algorithm SHA256).Hash.ToLowerInvariant()
    if ($item.Length -ne $Size -or $hash -ne $Sha) {
        throw "Runtime verification failed (size=$($item.Length), sha256=$hash)"
    }
    [System.IO.File]::Move($tmp, $target)
    Write-Host "Official pinned runtime verified. No model weights downloaded."
    Write-Host $target
} finally {
    if (Test-Path $tmp) { Remove-Item $tmp -Force }
}
