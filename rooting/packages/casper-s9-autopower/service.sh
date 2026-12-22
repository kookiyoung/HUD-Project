#!/system/bin/sh
# Casper S9 AutoPower & HUD Launcher (Magisk late_start service)
# 1. Launches Casper-S9-HUD on boot and whenever external power transitions OFF -> ON.
# 2. Waits SHUTDOWN_DELAY_SEC (default 60s) after external power is cut; if power does
#    not return, cleanly shuts down the device.
# 3. ACC-safe: checks /sys/class/sec/switch/vbus_value (>= 4) which remains 5V even
#    when ACC sets batt_slate_mode=1 (where usb/online drops to 0).

DATA_DIR="/data/adb/casper_autopower"
LOG_FILE="$DATA_DIR/power.log"
CONF_FILE="$DATA_DIR/config.sh"
PID_FILE="/dev/.casper_autopower.pid"

SHUTDOWN_DELAY_SEC=60
POLL_INTERVAL_SEC=2
BOOT_GRACE_SEC=20
HUD_COMPONENT="com.casper.s9hud/.MainActivity"
HUD_PKG="com.casper.s9hud"
WL_NAME="casper_autopower_countdown"
wl_held=0

mkdir -p "$DATA_DIR"

if [ -f "$CONF_FILE" ]; then
    . "$CONF_FILE"
fi

# Keep log bounded
if [ -f "$LOG_FILE" ]; then
    tail -n 200 "$LOG_FILE" > "$LOG_FILE.tmp" 2>/dev/null && mv "$LOG_FILE.tmp" "$LOG_FILE"
fi

log() {
    echo "$(date '+%Y-%m-%d %H:%M:%S') [autopower] $*" >> "$LOG_FILE"
}

# Prevent duplicate daemon instances
if [ -f "$PID_FILE" ]; then
    OLD_PID=$(cat "$PID_FILE" 2>/dev/null)
    if [ -n "$OLD_PID" ] && [ -d "/proc/$OLD_PID" ] && [ "$OLD_PID" != "$$" ]; then
        if grep -q "casper-s9-autopower" "/proc/$OLD_PID/cmdline" 2>/dev/null; then
            log "Existing daemon PID=$OLD_PID still running, exiting."
            exit 0
        fi
    fi
fi
echo "$$" > "$PID_FILE"

read_int() {
    val=$(cat "$1" 2>/dev/null | tr -d ' \t\r\n')
    case "$val" in
        ''|*[!0-9-]*) echo "0" ;;
        *) echo "$val" ;;
    esac
}

has_external_power() {
    vbus=$(read_int /sys/class/sec/switch/vbus_value)
    if [ "$vbus" -ge 4 ]; then
        return 0
    fi
    if [ "$(read_int /sys/class/power_supply/usb/online)" -eq 1 ]; then
        return 0
    fi
    if [ "$(read_int /sys/class/power_supply/ac/online)" -eq 1 ]; then
        return 0
    fi
    if [ "$(read_int /sys/class/power_supply/wireless/online)" -eq 1 ]; then
        return 0
    fi
    return 1
}

is_shutdown_disabled() {
    [ -f "$DATA_DIR/disabled" ] || [ -f "/sdcard/casper_no_shutdown" ]
}

acquire_countdown_wakelock() {
    if [ "$wl_held" -eq 0 ] && [ -w /sys/power/wake_lock ]; then
        if echo "$WL_NAME" > /sys/power/wake_lock 2>/dev/null; then
            wl_held=1
        fi
    fi
}

release_countdown_wakelock() {
    if [ "$wl_held" -eq 1 ] && [ -w /sys/power/wake_unlock ]; then
        echo "$WL_NAME" > /sys/power/wake_unlock 2>/dev/null || true
        wl_held=0
    fi
}

trap 'release_countdown_wakelock' EXIT INT TERM

launch_hud() {
    reason="$1"
    log "Launching HUD ($reason)"
    input keyevent KEYCODE_WAKEUP </dev/null >/dev/null 2>&1
    wm dismiss-keyguard </dev/null >/dev/null 2>&1
    am_out=$(am start --user 0 -n "$HUD_COMPONENT" --es power_event CONNECTED </dev/null 2>&1)
    am_rc=$?
    log "am start rc=$am_rc: $(echo "$am_out" | tr '\n' ' ')"
    return $am_rc
}

# Wait for Android boot completion
while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 1
done

log "Daemon started v1.1 (PID=$$, delay=${SHUTDOWN_DELAY_SEC}s, poll=${POLL_INTERVAL_SEC}s, grace=${BOOT_GRACE_SEC}s)"

sleep 2
tries=0
while [ "$tries" -lt 6 ]; do
    launch_hud "boot-try-$tries" && break
    tries=$((tries + 1))
    sleep 3
done
sleep 4
if ! dumpsys window 2>/dev/null | grep -q "mCurrentFocus=.*$HUD_PKG"; then
    launch_hud "boot-focus-retry"
fi

# Initial boot grace period before arming unplug shutdown countdown
if [ "$BOOT_GRACE_SEC" -gt 0 ]; then
    sleep "$BOOT_GRACE_SEC"
fi

was_powered=1
if has_external_power; then
    was_powered=1
    log "Initial power state: POWERED (vbus=$(read_int /sys/class/sec/switch/vbus_value))"
else
    was_powered=0
    log "Initial power state: UNPOWERED (vbus=$(read_int /sys/class/sec/switch/vbus_value))"
fi

unplug_start_ts=0
unplug_sec=0
logged_20=0
logged_40=0

while true; do
    if has_external_power; then
        if [ "$was_powered" -eq 0 ]; then
            log "External power restored (vbus=$(read_int /sys/class/sec/switch/vbus_value)); cancelling countdown (was ${unplug_sec}s)"
            launch_hud "power-restored"
        fi
        release_countdown_wakelock
        was_powered=1
        unplug_start_ts=0
        unplug_sec=0
        logged_20=0
        logged_40=0
    else
        if is_shutdown_disabled; then
            if [ "$unplug_sec" -ne 0 ] || [ "$unplug_start_ts" -ne 0 ]; then
                log "Auto-shutdown disabled by flag file; resetting countdown."
            fi
            release_countdown_wakelock
            unplug_start_ts=0
            unplug_sec=0
            logged_20=0
            logged_40=0
            was_powered=0
        else
            now_ts=$(date +%s)
            if [ "$unplug_start_ts" -eq 0 ]; then
                acquire_countdown_wakelock
                unplug_start_ts="$now_ts"
                unplug_sec=0
                logged_20=0
                logged_40=0
                log "External power lost (vbus=$(read_int /sys/class/sec/switch/vbus_value)); starting ${SHUTDOWN_DELAY_SEC}s shutdown countdown (wakelock=$wl_held)"
                am broadcast -a com.casper.s9hud.ACTION_POWER_STATE -p "$HUD_PKG" --es power_event DISCONNECTED >/dev/null 2>&1
            else
                delta=$((now_ts - unplug_start_ts))
                if [ "$delta" -lt "$unplug_sec" ]; then
                    unplug_sec=$((unplug_sec + POLL_INTERVAL_SEC))
                    unplug_start_ts=$((now_ts - unplug_sec))
                else
                    unplug_sec="$delta"
                fi
            fi
            was_powered=0
            if [ "$logged_20" -eq 0 ] && [ "$unplug_sec" -ge 20 ]; then
                logged_20=1
                log "Unplugged countdown: ${unplug_sec}/${SHUTDOWN_DELAY_SEC}s"
            fi
            if [ "$logged_40" -eq 0 ] && [ "$unplug_sec" -ge 40 ]; then
                logged_40=1
                log "Unplugged countdown: ${unplug_sec}/${SHUTDOWN_DELAY_SEC}s"
            fi
            if [ "$unplug_sec" -ge "$SHUTDOWN_DELAY_SEC" ]; then
                # Final safety re-check before shutdown
                if has_external_power; then
                    log "Power returned at final check; cancelling shutdown."
                    release_countdown_wakelock
                    launch_hud "power-restored-final"
                    was_powered=1
                    unplug_start_ts=0
                    unplug_sec=0
                    logged_20=0
                    logged_40=0
                elif is_shutdown_disabled; then
                    log "Auto-shutdown disabled at final check; aborting shutdown."
                    release_countdown_wakelock
                    unplug_start_ts=0
                    unplug_sec=0
                    logged_20=0
                    logged_40=0
                else
                    log "No external power for ${unplug_sec}s; shutting down now."
                    release_countdown_wakelock
                    sync
                    setprop sys.powerctl shutdown
                    sleep 10
                    reboot -p
                    exit 0
                fi
            fi
        fi
    fi
    sleep "$POLL_INTERVAL_SEC"
done
