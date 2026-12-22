#Requires -Version 5.1
<#
.SYNOPSIS
    Restores USB approval popups on Galaxy S9 while completely blocking wired Android Auto.
.DESCRIPTION
    1. Re-enables system notification popups needed for USB accessory / debugging approval dialogs
       (heads_up_notifications_enabled=1, zen_mode=0, POST_NOTIFICATION allow for android/systemui/settings),
       while keeping ringtone/notification sound volume muted (silent HUD mode).
    2. Ensures SystemUI USB permission/accessory activities are enabled.
    3. Completely disables wired Android Auto packages on S9 (com.google.android.projection.gearhead,
       drivelink, etc.) so connecting S9 to the Casper Gen5W front USB port never hijacks Wireless AA
       from the main phone.
    Use -RestoreAA to re-enable Android Auto packages on S9 if needed later.
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [switch]$RestoreAA
)

$ErrorActionPreference = 'Continue'

function Resolve-TargetSerial([string]$PreferredSerial) {
    $lines = & adb devices -l 2>$null
    $devices = @()
    foreach ($line in $lines) {
        $text = "$line".Trim()
        if ($text -match '^(\S+)\s+device\b(.*)$') {
            $devices += [pscustomobject]@{
                Serial = $Matches[1]
                Extra  = $Matches[2]
            }
        }
    }
    if ($devices.Count -eq 0) {
        Write-Host "[ERROR] No authorized ADB device found. Connect Galaxy S9 via USB first." -ForegroundColor Red
        exit 2
    }
    if ($PreferredSerial) {
        $match = $devices | Where-Object { $_.Serial -eq $PreferredSerial } | Select-Object -First 1
        if (-not $match) {
            Write-Host "[ERROR] Device '$PreferredSerial' not found or not authorized." -ForegroundColor Red
            exit 2
        }
        return $match.Serial
    }
    $s9 = $devices | Where-Object { $_.Extra -match 'SM_G960N|starlteks' } | Select-Object -First 1
    if ($s9) { return $s9.Serial }
    return $devices[0].Serial
}

$target = Resolve-TargetSerial $Serial
$suId = (& adb -s $target shell "su -c id 2>/dev/null" | Out-String).Trim()
$hasRoot = ($suId -match 'uid=0\(root\)')

function Invoke-S9Shell([string]$Script) {
    $lf = $Script -replace "`r`n", "`n"
    if ($hasRoot) {
        $lf | & adb -s $target shell "su -c sh"
    } else {
        $lf | & adb -s $target shell "sh"
    }
}

$AaCandidates = @(
    'com.google.android.projection.gearhead',
    'com.google.android.projection.sink',
    'com.samsung.android.drivelink.stub',
    'com.sec.android.automotive.drivelink'
)

if ($RestoreAA) {
    Write-Host "=== Restoring Android Auto packages on $target ===" -ForegroundColor Cyan
    $restoreLines = @()
    foreach ($pkg in $AaCandidates) {
        $restoreLines += "pm enable --user 0 $pkg 2>/dev/null || pm enable $pkg 2>/dev/null || true"
    }
    $restoreLines += "pm enable com.google.android.gms/com.google.android.gms.car.FirstActivity 2>/dev/null || true"
    Invoke-S9Shell ($restoreLines -join "`n")
    Write-Host "[OK] Android Auto packages and GMS car AOA activity re-enabled (if installed)." -ForegroundColor Green
    exit 0
}

Write-Host "=== Casper-S9-HUD: USB Popup Restore + Wired AA Block ($target | root=$hasRoot) ===" -ForegroundColor Cyan

$cmds = @(
    'echo "[1/3] Restoring USB approval popups & system notifications (audio stays muted)..."',
    'settings put global heads_up_notifications_enabled 1',
    'settings put global zen_mode 0',
    'cmd notification set_dnd off 2>/dev/null || true',
    'settings put secure lock_screen_show_notifications 1',
    'settings put secure lock_screen_allow_private_notifications 1',
    'cmd appops set com.android.settings POST_NOTIFICATION allow 2>/dev/null || true',
    'cmd appops set com.android.systemui POST_NOTIFICATION allow 2>/dev/null || true',
    'cmd appops set com.sec.usbsettings POST_NOTIFICATION allow 2>/dev/null || true',
    'cmd appops set android POST_NOTIFICATION allow 2>/dev/null || true',
    'pm enable --user 0 com.android.systemui/com.android.systemui.usb.UsbPermissionActivity 2>/dev/null || true',
    'pm enable --user 0 com.android.systemui/com.android.systemui.usb.UsbAccessoryUriActivity 2>/dev/null || true',
    'pm enable --user 0 com.android.systemui/com.android.systemui.usb.UsbConfirmActivity 2>/dev/null || true',
    'pm enable --user 0 com.android.systemui/com.android.systemui.usb.UsbResolverActivity 2>/dev/null || true',
    'echo "[2/3] Ensuring notification/ringtone audio stays silent..."',
    'settings put system volume_notification 0',
    'settings put system volume_notification_speaker 0',
    'settings put system volume_ring 0',
    'settings put system volume_ring_speaker 0',
    'settings put system SEM_VIBRATION_NOTIFICATION_INTENSITY 0',
    'settings put global mode_ringer 0',
    'echo "[3/3] Completely disabling wired Android Auto / DriveLink packages..."',
    'ALL_AA=$(pm list packages 2>/dev/null | sed "s/^package://" | grep -iE "^(com\.google\.android\.projection\.|com\.samsung\.android\.drivelink|com\.sec\.android\.automotive\.drivelink)|gearhead|androidauto" | sort -u)',
    'if [ -z "$ALL_AA" ]; then echo "  (no Android Auto package installed)"; fi',
    'for pkg in $ALL_AA; do',
    '  echo "  -> blocking: $pkg"',
    '  am force-stop "$pkg" 2>/dev/null || true',
    '  pm disable-user --user 0 "$pkg" 2>&1 || pm disable "$pkg" 2>&1 || true',
    'done',
    'echo "  -> blocking GMS AOA activity: com.google.android.gms/com.google.android.gms.car.FirstActivity"',
    'pm disable com.google.android.gms/com.google.android.gms.car.FirstActivity 2>&1 || true',
    'echo "=== VERIFY ==="',
    'echo "heads_up=$(settings get global heads_up_notifications_enabled) zen_mode=$(settings get global zen_mode) mode_ringer=$(settings get global mode_ringer)"',
    'echo "settings_noti=$(cmd appops get com.android.settings POST_NOTIFICATION 2>/dev/null | tr ''\n'' '' '')"',
    'echo "systemui_noti=$(cmd appops get com.android.systemui POST_NOTIFICATION 2>/dev/null | tr ''\n'' '' '')"',
    'echo "usbsettings_noti=$(cmd appops get com.sec.usbsettings POST_NOTIFICATION 2>/dev/null | tr ''\n'' '' '')"',
    'ENABLED_AA=$(pm list packages -e 2>/dev/null | sed "s/^package://" | grep -iE "^(com\.google\.android\.projection\.|com\.samsung\.android\.drivelink|com\.sec\.android\.automotive\.drivelink)|gearhead|androidauto" || true)',
    'if [ -z "$ENABLED_AA" ]; then',
    '  echo "AA_BLOCKED=OK (0 enabled Android Auto packages)"',
    'else',
    '  echo "AA_BLOCKED=WARN still enabled: $ENABLED_AA"',
    'fi',
    'USB_DUMP=$(dumpsys usb 2>/dev/null || true)',
    'if echo "$USB_DUMP" | grep -q "com\.google\.android\.gms\.car\.FirstActivity"; then',
    '  echo "GMS_CAR_AOA=WARN still registered in dumpsys usb"',
    'else',
    '  echo "GMS_CAR_AOA=BLOCKED"',
    'fi',
    'if echo "$USB_DUMP" | grep -q "com\.casper\.s9hud\.MainActivity"; then',
    '  echo "HUD_AOA_FILTER=OK"',
    'else',
    '  echo "HUD_AOA_FILTER=WARN missing from dumpsys usb"',
    'fi'
)

Invoke-S9Shell ($cmds -join "`n")
Write-Host ""
Write-Host "[OK] S9 is now ready for USB AOA approval popups with wired Android Auto completely blocked." -ForegroundColor Green
Write-Host "[TIP] Re-enable AA later only if needed: .\scripts\setup_s9_usb_aoa_ready.ps1 -RestoreAA" -ForegroundColor Yellow
exit 0
