# Project: ZReader
# Copyright (C) 2026 Zekalryn
# Author: Zekalryn
# Website: https://read.zkryn.com
# SPDX-License-Identifier: GPL-3.0-only

$ErrorActionPreference = "Stop"

Set-Location ""

.\gradlew.bat :app:assembleRelease

if ($LASTEXITCODE -ne 0) {
    throw "Build failed"
}
