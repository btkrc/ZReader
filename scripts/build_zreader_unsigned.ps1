# Project: ZReader
# Copyright (C) 2026 Zekalryn
# Author: Zekalryn
# Website: https://read.zkryn.com
# SPDX-License-Identifier: GPL-3.0-only

[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"
$PSNativeCommandUseErrorActionPreference = $false
$projectRoot = Split-Path -Parent $PSScriptRoot
$gradle = Join-Path $projectRoot "gradlew.bat"
$apk = Join-Path $projectRoot "app\build\outputs\apk\release\app-release-unsigned.apk"

Push-Location -LiteralPath $projectRoot
try {
    & $gradle :app:assembleRelease
    if ($LASTEXITCODE -ne 0) {
        throw "Release APK 构建失败，Gradle 退出码：$LASTEXITCODE"
    }
    if (!(Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw "构建完成，但找不到未签名 APK：$apk"
    }
    Write-Host "未签名 APK：$apk"
} finally {
    Pop-Location
}
