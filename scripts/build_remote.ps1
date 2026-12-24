# Project: ZReader
# Copyright (C) 2026 Zekalryn
# Author: Zekalryn
# Website: https://read.zkryn.com
# SPDX-License-Identifier: GPL-3.0-only

[CmdletBinding()]
param(
    [string]$Device,
    [string]$Keystore,
    [string]$ProjectRoot = $env:ZREADER_PROJECT_ROOT
)

$ErrorActionPreference = "Stop"
if (!$Keystore) {
    $Keystore = @(
        (Join-Path (Get-Location).Path "ZReader.jks")
        (Join-Path $PSScriptRoot "ZReader.jks")
        $env:ZREADER_KEYSTORE
    ) | Where-Object { $_ -and (Test-Path -LiteralPath $_ -PathType Leaf) } | Select-Object -First 1
}
if ([string]::IsNullOrWhiteSpace($Keystore) -or !(Test-Path -LiteralPath $Keystore -PathType Leaf)) {
    throw "当前目录和脚本目录中找不到 ZReader.jks。也可用 -Keystore 或 ZREADER_KEYSTORE 指定文件。"
}
$Keystore = (Resolve-Path -LiteralPath $Keystore).ProviderPath

$candidates = if ($ProjectRoot) { @($ProjectRoot) } else {
    @($PSScriptRoot, (Split-Path -Parent $PSScriptRoot),
        (Join-Path $env:USERPROFILE "AndroidStudioProjects\ZReader"))
}
foreach ($candidate in $candidates) {
    $build = Join-Path $candidate "scripts\build_zreader_unsigned.ps1"
    $sign = Join-Path $candidate "scripts\sign-zreader.ps1"
    if ((Test-Path -LiteralPath (Join-Path $candidate "gradlew.bat") -PathType Leaf) -and
        (Test-Path -LiteralPath $build -PathType Leaf) -and (Test-Path -LiteralPath $sign -PathType Leaf)) {
        & $build
        & $sign -Keystore $Keystore -Device $Device -AutoDevice
        return
    }
}

throw "找不到 ZReader 项目。请用 -ProjectRoot 或 ZREADER_PROJECT_ROOT 指定仓库根目录。"
