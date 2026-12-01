# Project: ZReader
# Copyright (C) 2026 Zekalryn
# Author: Zekalryn
# Website: https://read.zkryn.com
# SPDX-License-Identifier: GPL-3.0-only

param([string]$Device = "")

$ErrorActionPreference = "Stop"

# Configuration
$ks = ""
$alias = "zreader"
$dir = ""
$id = adb -d get-serialno

$inputApk = Join-Path $dir "app-release-unsigned.apk"
$aligned = Join-Path $dir "app-release-aligned.apk"
$outputApk = Join-Path $dir "ZReader-release.apk"

# Android SDK
$sdk = $env:ANDROID_HOME
if (!$sdk) {
    $sdk = $env:ANDROID_SDK_ROOT
}
if (!$sdk) {
    $sdk = "$env:LOCALAPPDATA\Android\Sdk"
}

# Java
if (Test-Path "") {
    $env:JAVA_HOME = ""
}

# Locate Build Tools
$tools = Get-ChildItem "$sdk\build-tools" -Directory |
    Where-Object {
        $_.Name -match '^\d+\.\d+\.\d+$' -and
        (Test-Path "$($_.FullName)\apksigner.bat") -and
        (Test-Path "$($_.FullName)\zipalign.exe")
    } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1

if (!$tools) { throw "Build Tools not found" }

$signer = "$($tools.FullName)\apksigner.bat"
$zipalign = "$($tools.FullName)\zipalign.exe"
$adb = "$sdk\platform-tools\adb.exe"

# Check files
if (!(Test-Path $ks)) { throw "Keystore not found" }
if (!(Test-Path $inputApk)) { throw "APK not found" }

# Align APK
Write-Host "[1/4] Aligning APK..." -ForegroundColor Cyan
& $zipalign -P 16 -f 4 $inputApk $aligned
if ($LASTEXITCODE -ne 0) { throw "Alignment failed" }

# Sign APK
Write-Host "[2/4] Signing APK..." -ForegroundColor Cyan
& $signer sign --ks $ks --ks-key-alias $alias `
    --out $outputApk $aligned
if ($LASTEXITCODE -ne 0) { throw "Signing failed" }

# Verify signature
Write-Host "[3/4] Verifying APK..." -ForegroundColor Cyan
& $signer verify --verbose --print-certs $outputApk
if ($LASTEXITCODE -ne 0) { throw "Verification failed" }

Remove-Item $aligned

# Optional installation
Write-Host "[4/4] Installation..." -ForegroundColor Cyan
if ($Device) {
    & $adb -s $Device install -r $outputApk
    if ($LASTEXITCODE -ne 0) { throw "Install failed" }
}

Write-Host "Completed: $outputApk" -ForegroundColor Green
