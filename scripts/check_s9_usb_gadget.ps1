#Requires -Version 5.1
<#
.SYNOPSIS
    Read-only USB ConfigFS / CDC-ACM (/dev/ttyGS0) pre-flight diagnostic for Galaxy S9 (SM-G960N).
.DESCRIPTION
    Makes ZERO modifications to the device. Inspects /config/usb_gadget/g1, /sys/class/android_usb,
    /dev/ttyGS*, active daemon holders (DR-daemon/ddexe, diagexe, adbd), kernel config flags,
    SELinux mode, and wireless ADB readiness.
#>
[CmdletBinding()]
param(
    [string]$Serial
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

Write-Host "=== S9 USB Gadget Read-Only Diagnostic ($target) ===" -ForegroundColor Cyan

$diagScript = @'
echo "--- USB Properties ---"
for p in sys.usb.configfs sys.usb.config sys.usb.state persist.sys.usb.config sys.usb.controller sys.usb.ffs.ready service.adb.tcp.port; do
  echo "$p=$(getprop $p)"
done
echo "selinux=$(getenforce 2>/dev/null)"
echo "wlan0_ip=$(ip -4 addr show wlan0 2>/dev/null | awk '/inet / {print $2}' | head -n 1)"

echo "--- /config/usb_gadget/g1 ---"
if [ -d /config/usb_gadget/g1 ]; then
  echo "g1_exists=YES"
  echo "idVendor=$(cat /config/usb_gadget/g1/idVendor 2>/dev/null)"
  echo "idProduct=$(cat /config/usb_gadget/g1/idProduct 2>/dev/null)"
  echo "UDC=$(cat /config/usb_gadget/g1/UDC 2>/dev/null)"
  echo "functions=$(ls -1 /config/usb_gadget/g1/functions 2>/dev/null | tr '\n' ' ')"
  echo "configs_b1=$(ls -1 /config/usb_gadget/g1/configs/b.1 2>/dev/null | tr '\n' ' ')"
  if [ -d /config/usb_gadget/g1/functions/acm.0 ]; then
    echo "acm.0=EXISTS port_num=$(cat /config/usb_gadget/g1/functions/acm.0/port_num 2>/dev/null)"
  else
    echo "acm.0=MISSING"
  fi
else
  echo "g1_exists=NO"
fi

echo "--- /sys/class/android_usb/android0 ---"
if [ -d /sys/class/android_usb/android0 ]; then
  echo "android0_functions=$(cat /sys/class/android_usb/android0/functions 2>/dev/null)"
  echo "android0_state=$(cat /sys/class/android_usb/android0/state 2>/dev/null)"
fi

echo "--- /dev/ttyGS* & /dev/usb-ffs ---"
ls -laZ /dev/ttyGS* 2>/dev/null || echo "(no /dev/ttyGS*)"
ls -la /dev/usb-ffs/adb 2>/dev/null | head -n 8 || echo "(no /dev/usb-ffs/adb)"

echo "--- Active holders (ttyGS / usb_ffs) ---"
if command -v lsof >/dev/null 2>&1; then
  lsof 2>/dev/null | grep -E 'ttyGS|usb-ffs|usb_mtp_gadget|android_ssusbcon' || echo "(no matching lsof entries)"
else
  echo "(lsof unavailable)"
fi

echo "--- Kernel Config Flags (/proc/config.gz) ---"
if [ -r /proc/config.gz ]; then
  zcat /proc/config.gz 2>/dev/null | grep -E '^(CONFIG_USB_CONFIGFS(_ACM|_F_FS|_SERIAL|_F_LB_SS)?=|# CONFIG_USB_CONFIGFS_(SERIAL|F_LB_SS) )'
else
  echo "(/proc/config.gz not readable)"
fi

echo "--- VERDICT ---"
ACM_OK="NO"
if [ -d /config/usb_gadget/g1/functions/acm.0 ] && [ -e /dev/ttyGS0 ]; then
  ACM_OK="YES (/dev/ttyGS0)"
fi
FFS_OK="NO"
if [ -d /config/usb_gadget/g1/functions/ffs.adb ] && [ -d /dev/usb-ffs/adb ]; then
  FFS_OK="YES"
fi
DDEXE_HOLD="NO"
if lsof 2>/dev/null | grep -q '/dev/ttyGS0'; then
  DDEXE_HOLD="YES ($(lsof 2>/dev/null | grep '/dev/ttyGS0' | awk '{print $1}' | tr '\n' ','))"
fi
echo "ACM_SUPPORT=$ACM_OK"
echo "FFS_ADB=$FFS_OK"
echo "DR_DAEMON_HOLDING_TTYGS0=$DDEXE_HOLD"
if [ "$ACM_OK" != "NO" ]; then
  echo "RECOMMENDED_MODE=CDC-ACM (/dev/ttyGS0 read-only, stop DR-daemon manually while keeping ffs.adb)"
else
  echo "RECOMMENDED_MODE=DEDICATED_BULK"
fi
'@

($diagScript -replace "`r`n", "`n") | & adb -s $target shell su
exit $LASTEXITCODE
