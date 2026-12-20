#Requires -Version 5.1
<#
.SYNOPSIS
    Controls and inspects the Casper S9 AutoPower & HUD Launcher Magisk module.
.DESCRIPTION
    Auto-selects the connected SM-G960N (ignoring emulators).
    Supports checking status, temporarily disabling auto-shutdown (for desk debugging),
    re-enabling auto-shutdown, and viewing power.log.
.PARAMETER Serial
    Optional ADB serial number of the target device.
.PARAMETER Status
    Show daemon status, enable/disable state, live power sysfs nodes, and recent logs (default).
.PARAMETER Disable
    Temporarily disable 60s auto-shutdown (creates /data/adb/casper_autopower/disabled).
.PARAMETER Enable
    Re-enable 60s auto-shutdown (removes disabled and /sdcard/casper_no_shutdown flags).
.PARAMETER Logs
    Print the tail of /data/adb/casper_autopower/power.log.
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [switch]$Status,
    [switch]$Disable,
    [switch]$Enable,
    [switch]$Logs
)

$ErrorActionPreference = 'Continue'

function Resolve-S9Serial {
    param([string]$RequestedSerial)
    $lines = & adb devices -l 2>$null | Where-Object { $_ -match '\s+device(\s|$)' }
    if ($RequestedSerial) {
        $match = $lines | Where-Object { $_ -match "^$([regex]::Escape($RequestedSerial))\s+device(\s|$)" } | Select-Object -First 1
        if (-not $match) { throw "Requested ADB device '$RequestedSerial' is not connected or unauthorized." }
        return $RequestedSerial
    }
    $s9Line = $lines | Where-Object { $_ -match 'model:SM_G960N' -or $_ -match 'product:starlteks' -or $_ -match 'device:starlteks' } | Select-Object -First 1
    if ($s9Line) { return ($s9Line -split '\s+')[0] }
    $physLine = $lines | Where-Object { $_ -notmatch '^emulator-' } | Select-Object -First 1
    if ($physLine) { return ($physLine -split '\s+')[0] }
    throw "No authorized physical Galaxy S9 ADB device found (emulators ignored)."
}

try {
    $TargetSerial = Resolve-S9Serial -RequestedSerial $Serial
} catch {
    Write-Host "[ERROR] $($_.Exception.Message)" -ForegroundColor Red
    exit 2
}

$suId = (& adb -s $TargetSerial shell 'su -c id' 2>$null | Out-String).Trim()
if ($suId -notmatch 'uid=0\(root\)') {
    Write-Host "[ERROR] Root access unavailable on $TargetSerial." -ForegroundColor Red
    exit 3
}

if ($Disable) {
    & adb -s $TargetSerial shell "su -c 'mkdir -p /data/adb/casper_autopower && touch /data/adb/casper_autopower/disabled'"
    Write-Host "[OK] Auto-shutdown DISABLED on $TargetSerial (/data/adb/casper_autopower/disabled created)." -ForegroundColor Yellow
    Write-Host "     HUD auto-launch on boot/power remains active." -ForegroundColor Cyan
    exit 0
}

if ($Enable) {
    & adb -s $TargetSerial shell "su -c 'rm -f /data/adb/casper_autopower/disabled /sdcard/casper_no_shutdown'"
    Write-Host "[OK] Auto-shutdown ENABLED on $TargetSerial." -ForegroundColor Green
    exit 0
}

if ($Logs) {
    Write-Host "=== /data/adb/casper_autopower/power.log ===" -ForegroundColor Cyan
    & adb -s $TargetSerial shell "su -c 'tail -n 60 /data/adb/casper_autopower/power.log 2>/dev/null || echo (no log yet)'"
    exit 0
}

# Default: Status
Write-Host "=== Casper S9 AutoPower Status ($TargetSerial) ===" -ForegroundColor Cyan

$statusScript = @'
PID=$(cat /dev/.casper_autopower.pid 2>/dev/null)
if [ -n "$PID" ] && [ -d "/proc/$PID" ]; then
  echo "DAEMON=RUNNING (PID=$PID)"
else
  echo "DAEMON=STOPPED"
fi
if [ -f /data/adb/casper_autopower/disabled ] || [ -f /sdcard/casper_no_shutdown ]; then
  echo "SHUTDOWN_GUARD=DISABLED"
else
  echo "SHUTDOWN_GUARD=ENABLED (60s)"
fi
echo "VBUS_VALUE=$(cat /sys/class/sec/switch/vbus_value 2>/dev/null)"
echo "ATTACHED_DEV=$(cat /sys/class/sec/switch/attached_dev 2>/dev/null)"
echo "USB_ONLINE=$(cat /sys/class/power_supply/usb/online 2>/dev/null)"
echo "AC_ONLINE=$(cat /sys/class/power_supply/ac/online 2>/dev/null)"
echo "WIRELESS_ONLINE=$(cat /sys/class/power_supply/wireless/online 2>/dev/null)"
echo "BATT_STATUS=$(cat /sys/class/power_supply/battery/status 2>/dev/null)"
echo "BATT_CAPACITY=$(cat /sys/class/power_supply/battery/capacity 2>/dev/null)"
echo "LOCKSCREEN_DISABLED=$(locksettings get-disabled 2>/dev/null)"
echo "--- LOG TAIL ---"
tail -n 15 /data/adb/casper_autopower/power.log 2>/dev/null || echo "(no log yet)"
'@

$statusScript | & adb -s $TargetSerial shell su
exit 0
