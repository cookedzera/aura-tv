#!/bin/sh
# (Re)install Aura and grant what its extras need, from Linux or a Mac: what setup-aura.ps1 does on Windows.
#   tools/setup-aura.sh 192.168.1.50            installs launcher/Aura.apk, then sets up
#   tools/setup-aura.sh 192.168.1.50 Aura.apk   the same with another file
#   tools/setup-aura.sh 192.168.1.50 --no-install   only the setup
#   --screensaver   also make Aura the TV's screensaver
set -u
APP=app.aura.home
HERE=$(cd "$(dirname "$0")" && pwd)
APK="$HERE/../launcher/Aura.apk"
TV=${AURA_TV:-}
INSTALL=1
SAVER=0
for a in "$@"; do
  case "$a" in
    --no-install) INSTALL=0 ;;
    --screensaver) SAVER=1 ;;
    *.apk) APK=$a ;;
    -*) echo "Unknown option: $a"; exit 2 ;;
    *) TV=$a ;;
  esac
done
[ -n "$TV" ] || { echo "Usage: $0 TV-ADDRESS [Aura.apk] [--no-install] [--screensaver]"; exit 2; }
case "$TV" in *:*|emulator-*) ;; *) TV="$TV:5555" ;; esac
ADB=${AURA_ADB:-adb}
command -v "$ADB" >/dev/null 2>&1 || { echo "adb isn't installed. Debian/Ubuntu: sudo apt install adb. Mac: brew install android-platform-tools."; exit 1; }

tv() { "$ADB" -s "$TV" shell "$@" </dev/null 2>/dev/null | tr -d '\r'; }
# one step; a TV that hasn't got this feature doesn't stop the rest
step() { name=$1; shift; out=$(tv "$@ ; echo aura-rc=\$?"); case "$out" in *aura-rc=0*) echo "  ok    $name" ;; *) echo "  skip  $name" ;; esac; }

case "$TV" in emulator-*) ;; *) echo "Connecting to $TV. Look at the TV: tick Always allow, then choose OK."; "$ADB" connect "$TV" >/dev/null 2>&1 ;; esac
n=0
until [ "$("$ADB" -s "$TV" get-state 2>/dev/null </dev/null | tr -d "\r")" = device ]; do
  n=$((n + 1))
  [ $n -ge 45 ] && { echo "The TV didn't answer. Is ADB debugging on, and this computer on the same network?"; exit 1; }
  sleep 2
  "$ADB" connect "$TV" >/dev/null 2>&1
done

if [ $INSTALL = 1 ]; then
  [ -f "$APK" ] || { echo "No file at $APK. Download Aura.apk and name it on the command line."; exit 1; }
  # nothing below may run unless Aura really installed
  out=$("$ADB" -s "$TV" install -r "$APK" 2>&1 </dev/null)
  case "$out" in *Success*) echo "Installed." ;; *) echo "$out"; echo "Aura didn't install, so nothing else on the TV was changed."; exit 1 ;; esac
elif [ -z "$(tv pm path $APP)" ]; then
  echo "Aura isn't installed on this TV."; exit 1
fi

SDK=$(tv getprop ro.build.version.sdk)
FIRE=0
[ "$(tv getprop ro.product.manufacturer)" = Amazon ] && FIRE=1
grant() { step "$1" "pm grant $APP android.permission.$2"; }
echo "Setting up:"
# Android 13+ greys out the Accessibility switch of an app installed from a file
[ "$SDK" -ge 33 ] && { step "restricted settings" "appops set $APP ACCESS_RESTRICTED_SETTINGS allow"; grant notifications POST_NOTIFICATIONS; }
[ "$SDK" -ge 31 ] && grant bluetooth BLUETOOTH_CONNECT
[ "$SDK" -ge 24 ] && step "home app" "cmd package set-home-activity $APP/.HomeActivity"
grant "home button, ad blocker" WRITE_SECURE_SETTINGS
if [ "$SDK" -ge 23 ]; then
  step settings "appops set $APP WRITE_SETTINGS allow"
  grant "wi-fi list" ACCESS_FINE_LOCATION
  grant "beat glow" RECORD_AUDIO
  step "stays on after standby" "dumpsys deviceidle whitelist +$APP"
  for o in AUTO_START APP_AUTO_START RUN_ANY_IN_BACKGROUND; do tv "appops set $APP $o allow" >/dev/null; done
fi
grant "continue watching" READ_TV_LISTINGS
grant "wi-fi name" DUMP
grant memory PACKAGE_USAGE_STATS
step "recent apps" "appops set $APP GET_USAGE_STATS allow"
if [ "$SDK" -ge 27 ]; then
  step "now playing" "cmd notification allow_listener $APP/$APP.MediaWatch"
else
  # before Android 8.1 the list itself is written, keeping whoever is on it
  cur=$(tv settings get secure enabled_notification_listeners)
  case "$cur" in ''|null) new=$APP/$APP.MediaWatch ;; *"$APP/"*) new=$cur ;; *) new="$cur:$APP/$APP.MediaWatch" ;; esac
  step "now playing" "settings put secure enabled_notification_listeners '$new'"
fi
step standby "dpm set-active-admin --user 0 $APP/.SleepAdmin"
[ $SAVER = 1 ] && step screensaver "settings put secure screensaver_components $APP/.Ambient && settings put secure screensaver_enabled 1 && settings put secure screensaver_activate_on_sleep 1"
echo "  ...   speed (about a minute)"
[ "$SDK" -ge 24 ] && step speed "cmd package compile -m speed -f $APP"
# last: Android restarts Aura for these two
grant "remote buttons" READ_LOGS
[ "$SDK" -ge 26 ] && step updates "appops set $APP REQUEST_INSTALL_PACKAGES allow"
tv "am start -n $APP/.HomeActivity" >/dev/null

echo
if [ $FIRE = 1 ]; then
  echo "Done. Last step, on the TV: Aura > Settings > Home button > On. Then open any app and press Home."
else
  echo "Done. Open any app and press Home. If it isn't Aura: Aura > Settings > Home button > On."
fi
