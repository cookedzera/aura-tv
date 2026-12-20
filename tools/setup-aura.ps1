# (Re)install Aura, request Home and grant the optional TV integrations.
# Use after a factory reset or if Android ever hands Home back to Google TV.
param(
    [string]$Tv = $env:AURA_TV,
    [switch]$DisableGoogleHome,  # also retire the Google TV home + its setup fallback (reversible)
    [switch]$Screensaver,       # only change the TV screensaver when explicitly requested
    [switch]$NearbyWifi          # turn on location services so Control Center can list nearby Wi-Fi
)
if (-not $Tv) { throw "Pass the TV's address, e.g. -Tv 192.168.1.50:5555, or set `$env:AURA_TV." }
$ErrorActionPreference = "Stop"
$adb = if ($env:AURA_ADB) { $env:AURA_ADB } else { "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe" }
if (-not (Test-Path $adb)) { $adb = "adb" }
$root = Split-Path -Parent $PSScriptRoot
$apk = Join-Path $root "launcher\Aura.apk"

& $adb connect $Tv | Out-Null
if (((& $adb -s $Tv get-state 2>&1) -join '') -notmatch 'device') { throw "TV $Tv not reachable over ADB" }

# Nothing below may run unless Aura really installed: a refused install (an older build over a
# newer one, a different signature, no room) would leave the TV pointed at an app that isn't there
$ErrorActionPreference = "Continue"  # adb's own error text is read below, not thrown as it arrives
$out = (& $adb -s $Tv install -r $apk 2>&1 | ForEach-Object { "$_" }) -join "`n"
$installed = $LASTEXITCODE -eq 0 -and $out -match '(?m)^Success'
$homeSet = $installed -and (((& $adb -s $Tv shell cmd package set-home-activity app.aura.home/.HomeActivity 2>&1 | ForEach-Object { "$_" }) -join "`n") -match 'Success')
$ErrorActionPreference = "Stop"
$out
if (-not $installed) { throw "Aura didn't install, so nothing else on the TV was changed." }
# Best-effort grants below: some TVs and sticks (Android 5.1-6, Fire TV, stripped ROMs) omit
# optional features such as device admin, live TV inputs, or runtime permissions; one missing
# feature must never abort the rest of setup.
function Grant-BestEffort([string]$desc, [scriptblock]$cmd) {
    $prev = $ErrorActionPreference
    $ErrorActionPreference = "Continue"
    try {
        & $cmd 2>&1 | Out-Null
    } finally {
        $ErrorActionPreference = $prev
    }
}
$sdk = [int](((& $adb -s $Tv shell getprop ro.build.version.sdk) -join '').Trim())
# Android 13+ greys out the Accessibility switch for apps installed from a file ("restricted setting")
if ($sdk -ge 33) {
    Grant-BestEffort "restricted settings" { & $adb -s $Tv shell appops set app.aura.home ACCESS_RESTRICTED_SETTINGS allow }
    Grant-BestEffort "notifications" { & $adb -s $Tv shell pm grant app.aura.home android.permission.POST_NOTIFICATIONS }
}
if ($sdk -ge 31) {
    Grant-BestEffort "bluetooth connect" { & $adb -s $Tv shell pm grant app.aura.home android.permission.BLUETOOTH_CONNECT }
}
if ($sdk -ge 23) {
    Grant-BestEffort "write settings" { & $adb -s $Tv shell appops set app.aura.home WRITE_SETTINGS allow }
    Grant-BestEffort "location" { & $adb -s $Tv shell pm grant app.aura.home android.permission.ACCESS_FINE_LOCATION }
    Grant-BestEffort "record audio" { & $adb -s $Tv shell pm grant app.aura.home android.permission.RECORD_AUDIO }
}
# some TVs end apps in standby and switch their services off with them; the last two are TCL's and Xiaomi's own
if ($sdk -ge 23) {
    Grant-BestEffort "after standby" { & $adb -s $Tv shell "dumpsys deviceidle whitelist +app.aura.home; for o in AUTO_START APP_AUTO_START; do appops set app.aura.home `$o allow; done" }
}
# force-lock only: lets the Standby button and sleep timer turn the TV off
Grant-BestEffort "device admin" { & $adb -s $Tv shell dpm set-active-admin --user 0 app.aura.home/.SleepAdmin }
# usage history for Habit Stage (read on the TV only) and a full ahead-of-time compile for speed
Grant-BestEffort "usage stats" { & $adb -s $Tv shell appops set app.aura.home GET_USAGE_STATS allow }
if ($sdk -ge 24) {
    Grant-BestEffort "aot compile" { & $adb -s $Tv shell cmd package compile -m speed -f app.aura.home }
}
# Now Playing: Android shares media sessions only with approved notification listeners.
# "cmd notification allow_listener" arrived in Android 8.1; before it (Fire OS 6 is Android 7.1) the
# setting itself is written, with any other listener already on it kept
$me = "app.aura.home/app.aura.home.MediaWatch"
if ($sdk -ge 27) {
    Grant-BestEffort "notification listener" { & $adb -s $Tv shell cmd notification allow_listener $me }
} else {
    Grant-BestEffort "notification listener legacy" {
        $cur = ((& $adb -s $Tv shell settings get secure enabled_notification_listeners) -join '').Trim()
        $list = if (-not $cur -or $cur -eq "null") { $me } elseif ($cur.Contains($me)) { $cur } else { "${cur}:${me}" }
        & $adb -s $Tv shell "settings put secure enabled_notification_listeners '$list'"
    }
}
# Continue Watching reads Android TV's Watch Next list (absent on Fire TV / sticks without Live TV)
Grant-BestEffort "tv listings" { & $adb -s $Tv shell pm grant app.aura.home android.permission.READ_TV_LISTINGS }
# the Wi-Fi sheet reads the connected network's name from the Wi-Fi service's status report, because
# Android 11 hides it from apps whenever location services are off
Grant-BestEffort "dump" { & $adb -s $Tv shell pm grant app.aura.home android.permission.DUMP }
# the remote's profile button and held volume keys while the Home button service filters keys
Grant-BestEffort "read logs" { & $adb -s $Tv shell pm grant app.aura.home android.permission.READ_LOGS }
# the process report (which apps hold memory, for Control Center's memory tile) also needs this granted
Grant-BestEffort "package usage stats" { & $adb -s $Tv shell pm grant app.aura.home android.permission.PACKAGE_USAGE_STATS }
# Settings > Block ads points the TV's Private DNS at AdGuard DNS; this lets Aura change that one setting
Grant-BestEffort "write secure settings" { & $adb -s $Tv shell pm grant app.aura.home android.permission.WRITE_SECURE_SETTINGS }
# Settings > Updates installs new releases from GitHub (Android still asks to confirm each one)
if ($sdk -ge 26) {
    Grant-BestEffort "install packages" { & $adb -s $Tv shell appops set app.aura.home REQUEST_INSTALL_PACKAGES allow }
}
# Test it before relying on it: on the Acer DIX41RKF, Google Play services switched location back off
# within a minute and Wi-Fi dropped each time, so that TV keeps it off (the sheet still toggles Wi-Fi,
# disconnects/reconnects, and hands "Other networks" to the system picker).
if ($NearbyWifi) { & $adb -s $Tv shell cmd location set-location-enabled true }
if ($Screensaver) {
    & $adb -s $Tv shell settings put secure screensaver_components app.aura.home/.Ambient
    & $adb -s $Tv shell settings put secure screensaver_enabled 1
    & $adb -s $Tv shell settings put secure screensaver_activate_on_sleep 1
    & $adb -s $Tv shell settings put secure screensaver_activate_on_dock 1
}
if ($DisableGoogleHome -and -not $homeSet) {
    "Google TV's home was left on: Android didn't accept Aura as Home, and with both off the TV would have none."
} elseif ($DisableGoogleHome) {
    & (Join-Path $PSScriptRoot "debloat.ps1") -Tv $Tv -IncludeGoogleTvHome
    & $adb -s $Tv shell cmd package set-home-activity app.aura.home/.HomeActivity
}
& $adb -s $Tv shell input keyevent KEYCODE_HOME
$homeApp = (& $adb -s $Tv shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME) | Select-Object -Last 1
if ("$homeApp" -match '^app\.aura\.home/') {
    "Home resolves to $homeApp. Open another app and press Home to check the remote."
} else {
    "Aura is installed. Home resolves to $homeApp. On the TV, open Aura > Settings > Home button and switch it on (a Fire TV always needs this), then test Home from another app."
}
