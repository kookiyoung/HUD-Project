#Requires -Version 5.1
<#
.SYNOPSIS
    Restores Galaxy S9 packages and system settings modified by debloat_s9.ps1.
#>
[CmdletBinding()]
param(
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$LogPath = Join-Path $ScriptDir 'disabled_packages.log'

$FallbackPackages = @(
    'com.samsung.android.bixby.agent',
    'com.samsung.android.bixby.wakeup',
    'com.samsung.android.bixby.service',
    'com.samsung.android.bixby.plmsync',
    'com.samsung.android.bixby.agent.dummy',
    'com.samsung.android.bixbyvision.framework',
    'com.samsung.android.app.spage',
    'com.samsung.android.visionintelligence',
    'com.sec.android.app.samsungapps',
    'com.samsung.android.scloud',
    'com.samsung.android.spay',
    'com.samsung.android.spayfw',
    'com.sec.android.app.shealth',
    'com.samsung.android.voc',
    'com.samsung.android.game.gamehome',
    'com.samsung.android.game.gametools',
    'com.samsung.android.game.gos',
    'com.samsung.android.aremoji',
    'com.samsung.android.ardrawing',
    'com.samsung.android.arzone',
    'com.samsung.android.kidsinstaller',
    'com.samsung.android.messaging',
    'com.samsung.android.email.provider',
    'com.samsung.android.email.sync',
    'com.samsung.android.calendar',
    'com.samsung.android.app.notes',
    'com.samsung.android.app.reminder',
    'com.samsung.android.app.tips',
    'com.samsung.android.oneconnect',
    'com.samsung.android.mateagent',
    'com.samsung.android.beaconmanager',
    'com.samsung.android.da.daagent',
    'com.samsung.android.rubin.app',
    'com.samsung.android.fmm',
    'com.samsung.android.samsungpass',
    'com.samsung.android.samsungpassautofill',
    'com.samsung.android.authfw',
    'com.samsung.android.forest',
    'com.samsung.android.app.social',
    'com.samsung.android.mobileservice',
    'com.sec.android.app.sbrowser',
    'com.sec.android.gallery3d',
    'com.sec.android.app.music',
    'com.sec.android.app.fm',
    'com.samsung.android.app.watchmanagerstub',
    'com.samsung.android.svoiceime',
    'com.skt.prod.dialer',
    'com.skt.tmap.ku',
    'com.skt.skaf.A000Z00040',
    'com.skt.skaf.OA00018282',
    'com.skt.t_smart_charge',
    'com.elevenst',
    'com.elevenst.deals',
    'com.iloen.melon',
    'com.kt.olleh.storefront',
    'com.kt.otv',
    'com.ktcs.whowho',
    'com.lguplus.appstore',
    'com.lguplus.mobile.cs',
    'com.uplus.onphone',
    'com.nhn.android.search',
    'com.kakao.talk',
    'com.google.android.youtube',
    'com.google.android.apps.maps',
    'com.google.android.gm',
    'com.google.android.apps.photos',
    'com.google.android.apps.docs',
    'com.google.android.music',
    'com.google.android.videos',
    'com.google.android.apps.tachyon',
    'com.android.chrome',
    'com.google.android.googlequicksearchbox',
    'com.facebook.katana',
    'com.facebook.system',
    'com.facebook.appmanager',
    'com.facebook.services',
    'com.microsoft.skydrive',
    'com.microsoft.office.excel',
    'com.microsoft.office.word',
    'com.microsoft.office.powerpoint',
    'com.linkedin.android',
    'com.netflix.mediaclient',
    'com.spotify.music'
)

$deviceLine = & adb devices 2>$null | Where-Object { $_ -match '^(\S+)\s+device$' } | Select-Object -First 1
if (-not $deviceLine) {
    Write-Host "[ERROR] No authorized ADB device found. Connect S9 with USB Debugging enabled." -ForegroundColor Red
    exit 2
}

$serial = ($deviceLine -split '\s+')[0]
Write-Host "=== Casper-S9-HUD Restore (Device: $serial | DryRun: $DryRun) ===" -ForegroundColor Cyan

# Build restore list from log + fallback list
$restoreSet = [System.Collections.Generic.HashSet[string]]::new()
if (Test-Path $LogPath) {
    Get-Content $LogPath | ForEach-Object {
        $line = $_.Trim()
        if ($line -ne '' -and -not $line.StartsWith('#')) { [void]$restoreSet.Add($line) }
    }
    Write-Host "Loaded $($restoreSet.Count) packages from $LogPath" -ForegroundColor Gray
}
foreach ($pkg in $FallbackPackages) { [void]$restoreSet.Add($pkg) }

# Only re-enable packages currently disabled
$disabledSet = [System.Collections.Generic.HashSet[string]]::new()
& adb -s $serial shell pm list packages -d 2>$null | ForEach-Object {
    $pkg = "$_".Trim() -replace '^package:', ''
    if ($pkg -ne '') { [void]$disabledSet.Add($pkg) }
}

$restoredCount = 0
$failedCount = 0

Write-Host "`n[1/2] Re-enabling disabled packages..." -ForegroundColor Yellow
foreach ($pkg in ($restoreSet | Sort-Object)) {
    if (-not $disabledSet.Contains($pkg)) { continue }
    if ($DryRun) {
        Write-Host "  [DRY-RUN] enable: $pkg" -ForegroundColor Gray
        $restoredCount++
        continue
    }
    $out = (& adb -s $serial shell pm enable $pkg 2>&1 | Out-String).Trim()
    if ($out -match 'enabled|new state: enabled') {
        Write-Host "  [OK] enabled: $pkg" -ForegroundColor Green
        $restoredCount++
    } else {
        Write-Host "  [WARN] failed: $pkg ($out)" -ForegroundColor DarkYellow
        $failedCount++
    }
}
Write-Host "  Summary: $restoredCount enabled/planned, $failedCount failed" -ForegroundColor Cyan

$restoreCommands = @(
    @{ Desc = 'Restore default airplane_mode_radios'; Args = @('shell', 'settings', 'put', 'global', 'airplane_mode_radios', 'cell,bluetooth,wifi,nfc,wimax') },
    @{ Desc = 'Disable Airplane Mode'; Args = @('shell', 'settings', 'put', 'global', 'airplane_mode_on', '0') },
    @{ Desc = 'Broadcast Airplane Mode off'; Args = @('shell', 'am', 'broadcast', '-a', 'android.intent.action.AIRPLANE_MODE', '--ez', 'state', 'false') },
    @{ Desc = 'Restore window animation scale 1.0'; Args = @('shell', 'settings', 'put', 'global', 'window_animation_scale', '1.0') },
    @{ Desc = 'Restore transition animation scale 1.0'; Args = @('shell', 'settings', 'put', 'global', 'transition_animation_scale', '1.0') },
    @{ Desc = 'Restore animator duration scale 1.0'; Args = @('shell', 'settings', 'put', 'global', 'animator_duration_scale', '1.0') },
    @{ Desc = 'Remove activity_manager_constants override'; Args = @('shell', 'settings', 'delete', 'global', 'activity_manager_constants') },
    @{ Desc = 'Restore screen off timeout to 60s'; Args = @('shell', 'settings', 'put', 'system', 'screen_off_timeout', '60000') },
    @{ Desc = 'Restore auto-brightness'; Args = @('shell', 'settings', 'put', 'system', 'screen_brightness_mode', '1') }
)

Write-Host "`n[2/2] Restoring system settings..." -ForegroundColor Yellow
foreach ($cmd in $restoreCommands) {
    if ($DryRun) {
        Write-Host "  [DRY-RUN] $($cmd.Desc): adb $($cmd.Args -join ' ')" -ForegroundColor Gray
    } else {
        $null = & adb -s $serial @($cmd.Args) 2>&1
        if ($LASTEXITCODE -eq 0) {
            Write-Host "  [OK] $($cmd.Desc)" -ForegroundColor Green
        } else {
            Write-Host "  [WARN] $($cmd.Desc) (exit $LASTEXITCODE)" -ForegroundColor DarkYellow
        }
    }
}

Write-Host "`nRestore complete. Reboot S9 if you want all services restarted cleanly." -ForegroundColor Cyan
exit 0
