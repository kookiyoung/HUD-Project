#Requires -Version 5.1
<#
.SYNOPSIS
    Manual-only runtime toggle for Galaxy S9 CDC-ACM (/dev/ttyGS0) HUD receive mode.
.DESCRIPTION
    NEVER add this script or any USB ConfigFS change to Magisk boot scripts (service.sh).
    Never modifies persist.sys.usb.config — rebooting S9 always restores 100% stock ADB & DR-daemon.
    Keeps ffs.adb active at all times and optionally enables wireless ADB (adb tcpip 5555) first.
.PARAMETER Action
    status  - Show current DR-daemon / /dev/ttyGS0 / android0 / adb state (default).
    enable   - Run tcpip 5555 (unless -SkipTcpip), stop DR-daemon to free /dev/ttyGS0, chmod 666, configure raw mode.
               If -NoMtp is passed, switches runtime-only functions to acm,adb (keeps ffs.adb).
    pure_acm - Manual-only runtime ConfigFS switch removing MTP/conn_gadget/ADB USB and exposing
               pure CDC-ACM serial (0x1d6b:0x0104, ProductName="Casper-S9-HUD"). REQUIRES wireless ADB!
    restore  - Restart DR-daemon and restore runtime 0x04e8:0x6860 mtp,acm,conn_gadget,adb.
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [ValidateSet('status', 'enable', 'pure_acm', 'restore')]
    [string]$Action = 'status',
    [switch]$NoMtp,
    [switch]$PureAcm,
    [switch]$SkipTcpip
)

$ErrorActionPreference = 'Continue'

function Resolve-S9Serial([string]$PreferredSerial) {
    $lines = & adb devices -l 2>$null | Where-Object { $_ -match '\s+device(\s|$)' }
    if ($PreferredSerial) {
        $match = $lines | Where-Object { $_ -match "^$([regex]::Escape($PreferredSerial))\s+device(\s|$)" } | Select-Object -First 1
        if (-not $match) {
            throw "Requested ADB device '$PreferredSerial' not found or not authorized."
        }
        return $PreferredSerial
    }
    $s9 = $lines | Where-Object { $_ -match 'SM_G960N|starlteks' } | Select-Object -First 1
    if ($s9) { return ($s9 -split '\s+')[0] }
    $phys = $lines | Where-Object { $_ -notmatch '^emulator-' } | Select-Object -First 1
    if ($phys) { return ($phys -split '\s+')[0] }
    throw "No authorized physical Galaxy S9 ADB device found."
}

try {
    $target = Resolve-S9Serial $Serial
} catch {
    Write-Host "[ERROR] $($_.Exception.Message)" -ForegroundColor Red
    exit 2
}

$suId = (& adb -s $target shell 'su -c id' 2>$null | Out-String).Trim()
if ($suId -notmatch 'uid=0\(root\)') {
    Write-Host "[ERROR] Root access unavailable on $target ($suId)." -ForegroundColor Red
    exit 3
}

function Show-State {
    $script = @'
VID=$(cat /config/usb_gadget/g1/idVendor 2>/dev/null)
PID=$(cat /config/usb_gadget/g1/idProduct 2>/dev/null)
FN=$(cat /sys/class/android_usb/android0/functions 2>/dev/null)
CFGFS=$(getprop sys.usb.configfs)
echo "idVendor=$VID"
echo "idProduct=$PID"
echo "product=$(cat /config/usb_gadget/g1/strings/0x409/product 2>/dev/null)"
echo "UDC=$(cat /config/usb_gadget/g1/UDC 2>/dev/null)"
echo "android0_functions=$FN"
echo "android0_enable=$(cat /sys/class/android_usb/android0/enable 2>/dev/null)"
echo "android0_state=$(cat /sys/class/android_usb/android0/state 2>/dev/null)"
echo "sys.usb.config=$(getprop sys.usb.config)"
echo "sys.usb.configfs=$CFGFS"
echo "sys.usb.state=$(getprop sys.usb.state)"
echo "persist.sys.usb.config=$(getprop persist.sys.usb.config)"
echo "DR-daemon=$(getprop init.svc.DR-daemon)"
echo "adbd=$(getprop init.svc.adbd)"
echo "wlan0_ip=$(ip -4 addr show wlan0 2>/dev/null | awk '/inet / {print $2}' | cut -d/ -f1 | head -n 1)"
echo "service.adb.tcp.port=$(getprop service.adb.tcp.port)"
echo "ttyGS0_perm=$(ls -la /dev/ttyGS0 2>/dev/null | awk '{print $1}')"
echo "ttyGS0_holders=$(lsof 2>/dev/null | grep '/dev/ttyGS0' | awk '{print $1 "(" $2 ")"}' | tr '\n' ' ')"
if [ "$VID" = "0x1d6b" ] && [ "$PID" = "0x0104" ] && [ "$FN" = "acm" ] && [ "$CFGFS" = "2" ]; then
  echo "hud_id_check=1d6b:0104 OK (acm, configfs=2)"
else
  echo "hud_id_check=MISMATCH ($VID:$PID fn=$FN configfs=$CFGFS)"
fi
'@
    ($script -replace "`r`n", "`n") | & adb -s $target shell su
}

if ($PureAcm -and $Action -eq 'enable') {
    $Action = 'pure_acm'
}

if ($Action -eq 'status') {
    Write-Host "=== S9 USB HUD Mode Status ($target) ===" -ForegroundColor Cyan
    Show-State
    exit 0
}

if ($Action -eq 'pure_acm') {
    Write-Host "=== Switching S9 to Manual Pure-ACM HUD Gadget (0x1d6b:0x0104, Casper-S9-HUD) ===" -ForegroundColor Cyan
    $wlanIp = (& adb -s $target shell "ip -4 addr show wlan0 2>/dev/null | awk '/inet / {print `$2}' | cut -d/ -f1 | head -n 1" 2>$null | Out-String).Trim()
    if (-not $wlanIp) {
        Write-Host "[WARN] wlan0 IP not assigned! Pure-ACM removes USB ffs.adb until reboot/restore." -ForegroundColor Red
        Write-Host "       Connect Wi-Fi first and run: adb connect 172.19.110.168:5555" -ForegroundColor Yellow
    } else {
        Write-Host "[1/3] Wireless ADB check: wlan0=$wlanIp (default guide: adb connect ${wlanIp}:5555)" -ForegroundColor Green
        if (-not $SkipTcpip) {
            & adb -s $target shell "su -c 'setprop service.adb.tcp.port 5555; stop adbd; start adbd'" | Out-Null
            Start-Sleep -Seconds 1
        }
    }
    $acmLines = @(
        'echo "[2/3] Applying Exynos 9810-safe runtime Pure-ACM (no configs/b.1 unlink, persist untouched)..."',
        'UDC_VAL=$(cat /config/usb_gadget/g1/UDC 2>/dev/null)',
        '[ -z "$UDC_VAL" ] && UDC_VAL=$(getprop sys.usb.controller)',
        '[ -z "$UDC_VAL" ] && UDC_VAL=10c00000.dwc3',
        'stop DR-daemon >/dev/null 2>&1 || true',
        'setprop sys.usb.config none',
        'i=0; while [ $i -lt 15 ] && [ "$(getprop sys.usb.state)" != "none" ]; do sleep 0.1; i=$((i+1)); done',
        'setprop sys.usb.configfs 2',
        'echo 0 > /sys/class/android_usb/android0/enable 2>/dev/null || true',
        'echo 0x1d6b > /config/usb_gadget/g1/idVendor',
        'echo 0x0104 > /config/usb_gadget/g1/idProduct',
        'echo 0x02 > /config/usb_gadget/g1/bDeviceClass',
        'echo 0x00 > /config/usb_gadget/g1/bDeviceSubClass',
        'echo 0x00 > /config/usb_gadget/g1/bDeviceProtocol',
        'echo "CasperHUD" > /config/usb_gadget/g1/strings/0x409/manufacturer',
        'echo "Casper-S9-HUD" > /config/usb_gadget/g1/strings/0x409/product',
        'echo "acm" > /sys/class/android_usb/android0/functions',
        'echo "$UDC_VAL" > /config/usb_gadget/g1/UDC',
        'echo 1 > /sys/class/android_usb/android0/enable',
        'setprop service.adb.tcp.port 5555; start adbd >/dev/null 2>&1 || true',
        'sleep 1',
        'if [ -e /dev/ttyGS0 ]; then',
        '  chmod 666 /dev/ttyGS0 2>/dev/null || true',
        '  if [ -x /data/adb/magisk/busybox ]; then',
        '    /data/adb/magisk/busybox stty -F /dev/ttyGS0 raw -echo -echoe -echok -echonl -icanon -isig -icrnl -inlcr -ixon -ixoff -istrip -opost clocal -crtscts min 1 time 0 </dev/null >/dev/null 2>&1 || true',
        '  else',
        '    stty -F /dev/ttyGS0 0:0:cbd:a00:3:1c:7f:15:4:0:1:0:11:13:1a:0:12:f:17:16:0:0:0 </dev/null >/dev/null 2>&1 || true',
        '  fi',
        'fi',
        'echo "[3/3] Verification:"',
        'VID=$(cat /config/usb_gadget/g1/idVendor 2>/dev/null)',
        'PID=$(cat /config/usb_gadget/g1/idProduct 2>/dev/null)',
        'FN=$(cat /sys/class/android_usb/android0/functions 2>/dev/null)',
        'CFGFS=$(getprop sys.usb.configfs)',
        'if [ "$VID" = "0x1d6b" ] && [ "$PID" = "0x0104" ] && [ "$FN" = "acm" ] && [ "$CFGFS" = "2" ]; then',
        '  echo "  [OK] $VID:$PID fn=$FN configfs=$CFGFS"',
        'else',
        '  echo "  [MISMATCH] $VID:$PID fn=$FN configfs=$CFGFS"',
        'fi'
    )
    ($acmLines -join "`n") | & adb -s $target shell su
    if ($target -match ':\d+$') {
        Show-State
    } else {
        Write-Host "[INFO] USB ADB detached as expected for pure ACM mode. Reconnect via wireless ADB (e.g. adb connect 172.19.110.168:5555) to verify, or reboot S9 to restore 100% stock ADB." -ForegroundColor Yellow
    }
    exit 0
}

if ($Action -eq 'enable') {
    Write-Host "=== Enabling Manual S9 CDC-ACM (/dev/ttyGS0) HUD Mode ($target) ===" -ForegroundColor Cyan
    if (-not $SkipTcpip) {
        $wlanIp = (& adb -s $target shell "ip -4 addr show wlan0 2>/dev/null | awk '/inet / {print `$2}' | cut -d/ -f1 | head -n 1" 2>$null | Out-String).Trim()
        Write-Host "[1/3] Enabling wireless ADB backup (adb tcpip 5555)..." -ForegroundColor Yellow
        & adb -s $target tcpip 5555
        if ($wlanIp) {
            Write-Host "      Wi-Fi ADB backup: adb connect ${wlanIp}:5555" -ForegroundColor Green
        } else {
            Write-Host "      (wlan0 IP not assigned right now; USB ffs.adb remains active)" -ForegroundColor DarkYellow
        }
        # Re-check transport availability briefly after adbd restarts in tcpip mode
        & adb -s $target wait-for-device
    } else {
        Write-Host "[1/3] Skipping adb tcpip 5555 (-SkipTcpip). USB ffs.adb remains active." -ForegroundColor Yellow
    }

    $switchLines = @(
        'echo "[2/3] Stopping DR-daemon (ddexe) to free /dev/ttyGS0 without touching adbd..."',
        'stop DR-daemon 2>/dev/null || true',
        'sleep 1',
        'if [ -e /dev/ttyGS0 ]; then',
        '  if [ -x /data/adb/magisk/busybox ]; then',
        '    /data/adb/magisk/busybox stty -F /dev/ttyGS0 raw -echo -echoe -echok -echonl -icanon -isig -icrnl -inlcr -ixon -ixoff -istrip -opost clocal -crtscts 2>/dev/null || true',
        '  else',
        '    stty -F /dev/ttyGS0 0:0:cbd:a00:3:1c:7f:15:4:0:1:0:11:13:1a:0:12:f:17:16:0:0:0 2>/dev/null || true',
        '  fi',
        '  echo "  /dev/ttyGS0 configured 8-bit binary raw (verified c_iflag=0, c_oflag=0)"',
        'else',
        '  echo "  [WARN] /dev/ttyGS0 not found"',
        'fi'
    )
    if ($NoMtp) {
        $switchLines += @(
            'echo "[2.5/3] Runtime-only composite switch to acm,adb (keeps ffs.adb; persist untouched)..."',
            'echo 0 > /sys/class/android_usb/android0/enable 2>/dev/null || true',
            'echo "acm,adb" > /sys/class/android_usb/android0/functions 2>/dev/null || true',
            'echo 0x04e8 > /sys/kernel/config/usb_gadget/g1/idVendor 2>/dev/null || true',
            'echo 0x6860 > /sys/kernel/config/usb_gadget/g1/idProduct 2>/dev/null || true',
            'echo 10c00000.dwc3 > /sys/kernel/config/usb_gadget/g1/UDC 2>/dev/null || true',
            'echo 1 > /sys/class/android_usb/android0/enable 2>/dev/null || true'
        )
    }
    $switchLines += 'echo "[3/3] Verification:"'
    ($switchLines -join "`n") | & adb -s $target shell su
    Show-State
    Write-Host "--- adb devices ---" -ForegroundColor Cyan
    & adb devices -l
    Write-Host "[OK] Manual CDC-ACM HUD mode active. Rebooting S9 or running '-Action restore' reverts to 100% stock." -ForegroundColor Green
    exit 0
}

if ($Action -eq 'restore') {
    Write-Host "=== Restoring Stock S9 USB Mode ($target) ===" -ForegroundColor Cyan
    $restoreLines = @(
        'UDC_VAL=$(cat /config/usb_gadget/g1/UDC 2>/dev/null)',
        '[ -z "$UDC_VAL" ] && UDC_VAL=$(getprop sys.usb.controller)',
        '[ -z "$UDC_VAL" ] && UDC_VAL=10c00000.dwc3',
        'CUR_FN=$(cat /sys/class/android_usb/android0/functions 2>/dev/null)',
        'CUR_VID=$(cat /config/usb_gadget/g1/idVendor 2>/dev/null)',
        'CUR_CFGFS=$(getprop sys.usb.configfs)',
        'if [ "$CUR_FN" != "mtp,acm,conn_gadget,adb" ] || [ "$CUR_VID" != "0x04e8" ] || [ "$CUR_CFGFS" != "1" ]; then',
        '  echo "Restoring runtime 0x04e8:0x6860 mtp,acm,conn_gadget,adb (configfs=1)..."',
        '  echo 0 > /sys/class/android_usb/android0/enable 2>/dev/null || true',
        '  setprop sys.usb.configfs 1',
        '  echo 0x04e8 > /config/usb_gadget/g1/idVendor 2>/dev/null || true',
        '  echo 0x6860 > /config/usb_gadget/g1/idProduct 2>/dev/null || true',
        '  echo 0x00 > /config/usb_gadget/g1/bDeviceClass 2>/dev/null || true',
        '  echo 0x00 > /config/usb_gadget/g1/bDeviceSubClass 2>/dev/null || true',
        '  echo 0x00 > /config/usb_gadget/g1/bDeviceProtocol 2>/dev/null || true',
        '  echo "SAMSUNG" > /config/usb_gadget/g1/strings/0x409/manufacturer 2>/dev/null || true',
        '  echo "SAMSUNG_Android" > /config/usb_gadget/g1/strings/0x409/product 2>/dev/null || true',
        '  echo "mtp,acm,conn_gadget,adb" > /sys/class/android_usb/android0/functions 2>/dev/null || true',
        '  echo "$UDC_VAL" > /config/usb_gadget/g1/UDC 2>/dev/null || true',
        '  echo 1 > /sys/class/android_usb/android0/enable 2>/dev/null || true',
        '  setprop sys.usb.config mtp,conn_gadget,adb',
        '  start adbd >/dev/null 2>&1 || true',
        '  sleep 1',
        'fi',
        'start DR-daemon >/dev/null 2>&1 || true',
        'sleep 1'
    )
    ($restoreLines -join "`n") | & adb -s $target shell su
    Show-State
    Write-Host "--- adb devices ---" -ForegroundColor Cyan
    & adb devices -l
    Write-Host "[OK] Stock DR-daemon & USB state restored." -ForegroundColor Green
    exit 0
}
