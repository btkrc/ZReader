# Project: ZReader
# Copyright (C) 2026 Zekalryn
# Author: Zekalryn
# Website: https://read.zkryn.com
# SPDX-License-Identifier: GPL-3.0-only

cd "$env:USERPROFILE\AndroidStudioProjects\ZReader"

$ids = @(adb devices | ForEach-Object {
    if ($_ -match '^(\S+)\s+device\s*$' -and $Matches[1] -notlike 'emulator-*') {
        $Matches[1]
    }
})

if ($ids.Count -ne 1) { throw "Expected exactly one physical device" }

powershell -NoProfile -ExecutionPolicy RemoteSigned -File "kyes" -Device $ids[0]
