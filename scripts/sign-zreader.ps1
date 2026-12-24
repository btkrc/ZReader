# Project: ZReader
# Copyright (C) 2026 Zekalryn
# Author: Zekalryn
# Website: https://read.zkryn.com
# SPDX-License-Identifier: GPL-3.0-only

[CmdletBinding()]
param(
    [string]$Device,
    [string]$Keystore = $env:ZREADER_KEYSTORE,
    [switch]$AutoDevice
)

$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $false
$projectRoot = Split-Path -Parent $PSScriptRoot
$outputDir = Join-Path $projectRoot "app\build\outputs\apk\release"
$inputApk = Join-Path $outputDir "app-release-unsigned.apk"
$outputApk = Join-Path $outputDir "ZReader-release.apk"

if ([string]::IsNullOrWhiteSpace($Keystore) -or !(Test-Path -LiteralPath $Keystore -PathType Leaf)) {
    throw "找不到签名 keystore。请用 -Keystore 或 ZREADER_KEYSTORE 指定现有文件。"
}
$Keystore = (Resolve-Path -LiteralPath $Keystore).ProviderPath
if (!(Test-Path -LiteralPath $inputApk -PathType Leaf)) { throw "找不到未签名 APK：$inputApk" }

$sdk = $env:ANDROID_HOME
if (!$sdk) { $sdk = $env:ANDROID_SDK_ROOT }
if (!$sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }
$buildTools = Join-Path $sdk "build-tools"
if (!(Test-Path -LiteralPath $buildTools -PathType Container)) { throw "找不到 Android Build Tools：$buildTools" }
$tools = Get-ChildItem -LiteralPath $buildTools -Directory |
    Where-Object {
        $_.Name -match '^\d+\.\d+\.\d+$' -and
        (Test-Path -LiteralPath (Join-Path $_.FullName "apksigner.bat") -PathType Leaf) -and
        (Test-Path -LiteralPath (Join-Path $_.FullName "zipalign.exe") -PathType Leaf)
    } |
    Sort-Object { [version]$_.Name } -Descending |
    Select-Object -First 1

if (!$tools) { throw "找不到同时提供 apksigner 和 zipalign 的 Android Build Tools。" }
$signer = Join-Path $tools.FullName "apksigner.bat"
$zipalign = Join-Path $tools.FullName "zipalign.exe"

if ($Device -or $AutoDevice) {
    $adb = Join-Path $sdk "platform-tools\adb.exe"
    if (!(Test-Path -LiteralPath $adb -PathType Leaf)) { throw "找不到 ADB：$adb" }
    if (!$Device) {
        $devices = & $adb devices
        if ($LASTEXITCODE -ne 0) { throw "ADB 枚举设备失败，退出码：$LASTEXITCODE" }
        $ids = @($devices | ForEach-Object {
            if ($_ -match '^(\S+)\s+device\s*$' -and $Matches[1] -notlike 'emulator-*') {
                $Matches[1]
            }
        })
        if ($ids.Count -ne 1) { throw "需要恰好一台已授权的真机，或通过 -Device 指定设备序列号。" }
        $Device = $ids[0]
    }
    $state = & $adb -s $Device get-state
    if ($LASTEXITCODE -ne 0 -or $state -ne "device") { throw "ADB 设备未连接或未授权：$Device" }
}

# 使用本次独立暂存产物，签名和验证成功后才发布、安装。
$staging = Join-Path $outputDir (".sign-" + [guid]::NewGuid().ToString("N"))
New-Item -Path $staging -ItemType Directory | Out-Null
try {
    $aligned = Join-Path $staging "app-release-aligned.apk"
    $signed = Join-Path $staging "ZReader-release.apk"

    Write-Host "对齐 APK"
    & $zipalign -P 16 -f 4 $inputApk $aligned
    if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $aligned -PathType Leaf)) {
        throw "APK 对齐失败，zipalign 退出码：$LASTEXITCODE"
    }

    Write-Host "签名 APK"
    & $signer sign --ks $Keystore --ks-key-alias zreader --out $signed $aligned
    if ($LASTEXITCODE -ne 0 -or !(Test-Path -LiteralPath $signed -PathType Leaf)) {
        throw "APK 签名失败，apksigner 退出码：$LASTEXITCODE"
    }

    Write-Host "验证 APK 签名"
    & $signer verify --verbose --print-certs $signed
    if ($LASTEXITCODE -ne 0) { throw "APK 签名验证失败，apksigner 退出码：$LASTEXITCODE" }

    Copy-Item -LiteralPath $signed -Destination $outputApk -Force
    Write-Host "已签名 APK：$outputApk"

    if ($Device) {
        Write-Host "覆盖安装到 $Device"
        & $adb -s $Device install -r $signed
        if ($LASTEXITCODE -ne 0) { throw "APK 传输或安装失败，ADB 退出码：$LASTEXITCODE" }
    }
} finally {
    foreach ($name in @("app-release-aligned.apk", "ZReader-release.apk")) {
        $temporaryApk = Join-Path $staging $name
        if (Test-Path -LiteralPath $temporaryApk -PathType Leaf) {
            Remove-Item -LiteralPath $temporaryApk -Force -ErrorAction Continue
        }
    }
    if (@(Get-ChildItem -LiteralPath $staging -Force).Count -eq 0) {
        Remove-Item -LiteralPath $staging -ErrorAction Continue
    }
}
