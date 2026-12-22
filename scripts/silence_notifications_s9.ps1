#Requires -Version 5.1
<#
.SYNOPSIS
    Silences distracting Android/Samsung/Magisk notifications, popups, and sounds for HUD mode on Galaxy S9.
.DESCRIPTION
    Applies complete silent HUD mode (heads-up off, total-silence DND zen_mode=2, edge lighting/LED/AOD off,
    zero notification/ringtone volume, POST_NOTIFICATION ignored for noisy packages, and disables nagging
    SetupWizard/FOTA/OMC/Weather packages via pm disable-user --user 0).
    Use -Restore to revert settings and re-enable packages.
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [switch]$Restore,
    [bool]$KeepUsbPopups = $true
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
        Write-Host "[ERROR] No authorized ADB device found." -ForegroundColor Red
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

$NoisyDisablePackages = @(
    'com.google.android.setupwizard',
    'com.sec.android.app.SecSetupWizard',
    'com.sec.android.app.setupwizardlegalprovider',
    'com.samsung.android.app.omcagent',
    'com.sec.android.soagent',
    'com.wssyncmldm',
    'com.sec.android.daemonapp'
)

$SuppressNotiPackages = @(
    'com.google.android.setupwizard',
    'com.google.android.gms',
    'com.android.vending',
    'com.android.providers.downloads',
    'com.samsung.android.app.omcagent',
    'com.samsung.android.themestore',
    'com.sec.android.daemonapp',
    'com.sec.android.app.samsungapps',
    'com.samsung.android.lool',
    'com.topjohnwu.magisk'
)
if (-not $KeepUsbPopups) {
    $SuppressNotiPackages = @('com.android.settings') + $SuppressNotiPackages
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

if ($Restore) {
    Write-Host "=== Casper-S9-HUD: Restoring Notifications on $target ===" -ForegroundColor Cyan
    $restoreCmds = @(
        'settings put global heads_up_notifications_enabled 1',
        'settings put global zen_mode 0',
        'settings put system edge_lighting 1',
        'settings put system notification_light_pulse 1',
        'settings put system aod_notifications 1',
        'settings put secure lock_screen_show_notifications 1',
        'settings put secure lock_screen_allow_private_notifications 1',
        'settings put system sound_effects_enabled 1',
        'settings put system haptic_feedback_enabled 1',
        'settings put global mode_ringer 2',
        'settings put system volume_notification 8',
        'settings put system volume_notification_speaker 8',
        'settings put system volume_ring 8',
        'settings put system SEM_VIBRATION_NOTIFICATION_INTENSITY 5',
        'cmd audio set-ringer-mode NORMAL 2>/dev/null || true'
    )
    foreach ($pkg in $SuppressNotiPackages) {
        $restoreCmds += "cmd appops set $pkg POST_NOTIFICATION allow 2>/dev/null || true"
    }
    foreach ($pkg in $NoisyDisablePackages) {
        $restoreCmds += "pm enable --user 0 $pkg 2>/dev/null || pm enable $pkg 2>/dev/null || true"
    }
    Invoke-S9Shell ($restoreCmds -join "`n")
    Write-Host "[OK] Notifications restored." -ForegroundColor Green
    exit 0
}

Write-Host "=== Casper-S9-HUD: Silencing All Notifications on $target (root=$hasRoot) ===" -ForegroundColor Cyan

$headsUpVal = if ($KeepUsbPopups) { '1' } else { '0' }
$zenVal = if ($KeepUsbPopups) { '0' } else { '2' }
$cmds = @(
    "echo `"[1/4] Configuring popups (KeepUsbPopups=$KeepUsbPopups), edge lighting, LED, AOD & UI sounds...`"",
    "settings put global heads_up_notifications_enabled $headsUpVal",
    "settings put global zen_mode $zenVal",
    'settings put system edge_lighting 0',
    'settings put system notification_light_pulse 0',
    'settings put system aod_notifications 0',
    "settings put secure lock_screen_show_notifications $headsUpVal",
    "settings put secure lock_screen_allow_private_notifications $headsUpVal",
    'settings put secure notification_badging 0',
    'settings put secure notification_bubbles 0',
    'settings put system sound_effects_enabled 0',
    'settings put system haptic_feedback_enabled 0',
    'echo "[2/4] Zeroing notification/ringtone volume & vibration (media untouched)..."',
    'settings put system volume_notification 0',
    'settings put system volume_notification_speaker 0',
    'settings put system volume_ring 0',
    'settings put system volume_ring_speaker 0',
    'settings put system SEM_VIBRATION_NOTIFICATION_INTENSITY 0',
    'settings put system vibrate_when_ringing 0',
    'settings put global mode_ringer 0',
    'cmd audio set-ringer-mode SILENT 2>/dev/null || true',
    'echo "[3/4] Disabling SetupWizard / FOTA / OMC / Weather packages..."'
)

foreach ($pkg in $NoisyDisablePackages) {
    $cmds += "if pm list packages -e 2>/dev/null | grep -q '^package:$pkg$'; then pm disable-user --user 0 $pkg 2>&1 || pm disable $pkg 2>&1 || true; fi"
}

$cmds += 'echo "[4/4] Suppressing POST_NOTIFICATION via appops for noisy packages..."'
if ($KeepUsbPopups) {
    $cmds += 'cmd appops set com.android.settings POST_NOTIFICATION allow 2>/dev/null || true'
    $cmds += 'cmd appops set com.android.systemui POST_NOTIFICATION allow 2>/dev/null || true'
    $cmds += 'cmd appops set android POST_NOTIFICATION allow 2>/dev/null || true'
}
foreach ($pkg in $SuppressNotiPackages) {
    $cmds += "cmd appops set $pkg POST_NOTIFICATION ignore 2>/dev/null || true"
}

$cmds += 'echo "=== VERIFY ==="'
$cmds += 'echo "heads_up=$(settings get global heads_up_notifications_enabled) zen_mode=$(settings get global zen_mode) edge_lighting=$(settings get system edge_lighting) mode_ringer=$(settings get global mode_ringer)"'
$cmds += 'echo "--- Active NotificationRecord ---"'
$cmds += 'dumpsys notification --noredact 2>/dev/null | grep -E "NotificationRecord\(|android\.title=" | head -n 30 || true'

Invoke-S9Shell ($cmds -join "`n")
Write-Host ""
Write-Host "[OK] Silent HUD mode applied. Rollback anytime with: .\scripts\silence_notifications_s9.ps1 -Restore" -ForegroundColor Green
Write-Host "[TIP] To hide Magisk's brief bottom toast, open Magisk -> Settings -> Superuser Notification -> None." -ForegroundColor Yellow
exit 0
