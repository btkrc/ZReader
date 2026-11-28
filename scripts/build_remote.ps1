cd "$env:USERPROFILE\AndroidStudioProjects\ZReader"

$ids = @(adb devices | ForEach-Object {
    if ($_ -match '^(\S+)\s+device\s*$' -and $Matches[1] -notlike 'emulator-*') {
        $Matches[1]
    }
})

if ($ids.Count -ne 1) { throw "Expected exactly one physical device" }

powershell -NoProfile -ExecutionPolicy RemoteSigned -File "D:\kyes\sign-zreader.ps1" -Device $ids[0]
