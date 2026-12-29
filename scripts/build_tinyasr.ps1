<#
.SYNOPSIS
    Rebuilds app/src/main/jniLibs/arm64-v8a/libtinyasr.so from tinyasr's Rust C API
    plus this app's JNI shim (app/src/main/cpp/tinyasr_jni.c).

.DESCRIPTION
    tinyasr is pinned to the commit Telegram 13.4.4 uses, so its TZF7 packs load:
        5144cc9dc6251fc6f451d59f3431e1664ab07fc3
    Fetch it once, next to this repo:
        git init ../tinyasr; cd ../tinyasr
        git remote add origin https://github.com/dkaraush/tinyasr.git
        git fetch --depth 1 origin 5144cc9dc6251fc6f451d59f3431e1664ab07fc3
        git checkout FETCH_HEAD

    Prerequisites: Rust (rustup target add aarch64-linux-android) and an Android
    NDK (the script picks $env:ANDROID_NDK_HOME, else the newest NDK under the
    SDK). No global +i8mm/+dotprod RUSTFLAGS: tinyasr dispatches those kernels
    at runtime (is_aarch64_feature_detected), so a plain release build stays
    safe on pre-ARMv8.2 phones while still using smmla/sdot where present.

    A prebuilt libtinyasr.so is committed under jniLibs, so a plain
    `gradlew assembleRelease` works without running this script. Rebuild only
    after changing tinyasr or the JNI shim.

.EXAMPLE
    .\scripts\build_tinyasr.ps1
    .\scripts\build_tinyasr.ps1 -TinyAsrDir C:\src\tinyasr -NdkDir C:\Android\Sdk\ndk\27.2.12479018
#>
[CmdletBinding()]
param(
    [string]$TinyAsrDir = "",
    [string]$NdkDir = $env:ANDROID_NDK_HOME,
    [int]$Api = 21
)

$ErrorActionPreference = "Stop"
if ([string]::IsNullOrWhiteSpace($PSScriptRoot)) {
    $PSScriptRoot = Split-Path -Parent $MyInvocation.MyCommand.Path
}
$repoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
if ([string]::IsNullOrWhiteSpace($TinyAsrDir)) {
    $TinyAsrDir = Join-Path $PSScriptRoot "..\..\tinyasr"
}

if ([string]::IsNullOrWhiteSpace($NdkDir)) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } elseif ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT }
           else { Join-Path $env:LOCALAPPDATA "Android\Sdk" }
    $ndkDir = Get-ChildItem (Join-Path $sdk "ndk") -Directory -ErrorAction SilentlyContinue |
        Sort-Object Name -Descending | Select-Object -First 1
    if (-not $ndkDir) { throw "No NDK found under $sdk\ndk - install one or pass -NdkDir" }
    $NdkDir = $ndkDir.FullName
}
$TinyAsrDir = (Resolve-Path $TinyAsrDir).Path
$clang = Join-Path $NdkDir "toolchains\llvm\prebuilt\windows-x86_64\bin\aarch64-linux-android$Api-clang.cmd"
if (-not (Test-Path $clang)) { throw "NDK clang not found: $clang" }
if (-not (Test-Path (Join-Path $TinyAsrDir "include\tinyasr.h"))) { throw "tinyasr checkout not found at $TinyAsrDir (see header comment)" }

$head = git -C $TinyAsrDir rev-parse HEAD 2>$null
if ($head -ne "5144cc9dc6251fc6f451d59f3431e1664ab07fc3") {
    Write-Warning "tinyasr HEAD is $head, expected 5144cc9dc6251fc6f451d59f3431e1664ab07fc3 (TZF7 packs may not load)"
}

Write-Host "Building tinyasr for aarch64-linux-android (API $Api)..."
$env:CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER = $clang
Push-Location $TinyAsrDir
try {
    cargo build --release --target aarch64-linux-android --features c-api
    if ($LASTEXITCODE -ne 0) { throw "cargo build failed" }
} finally { Pop-Location }

$staticLib = Join-Path $TinyAsrDir "target\aarch64-linux-android\release\libtinyasr.a"
$outDir = Join-Path $repoRoot "app\src\main\jniLibs\arm64-v8a"
$outSo = Join-Path $outDir "libtinyasr.so"
New-Item -ItemType Directory -Force $outDir | Out-Null

Write-Host "Linking libtinyasr.so (JNI shim + Rust staticlib)..."
& $clang -O2 -fPIC -shared "-Wl,-z,max-page-size=16384" `
    (Join-Path $repoRoot "app\src\main\cpp\tinyasr_jni.c") `
    -I (Join-Path $TinyAsrDir "include") $staticLib `
    -lm -ldl -llog -o $outSo
if ($LASTEXITCODE -ne 0) { throw "clang link failed" }
Write-Host "Wrote $outSo ($([math]::Round((Get-Item $outSo).Length/1MB,2)) MB)"
