#Requires -Version 5.1
<#
.SYNOPSIS
    Non-destructive debloat and low-latency HUD system tuning for Galaxy S9 (non-root ADB).
.DESCRIPTION
    Disables (pm disable-user --user 0) non-essential Samsung/carrier/Google apps instead of
    uninstalling them, logs every disabled package to scripts\disabled_packages.log for clean
    rollback via restore_s9.ps1, and applies HUD settings:
      - Airplane mode ON while keeping Wi-Fi active
      - Animation scales 0x
      - Background cached process limit (max_cached_processes=2)
      - Screen off timeout 15s (so unplugging power turns AMOLED off quickly) & manual brightness
.PARAMETER DryRun
    Print actions without modifying the device.
#>
[CmdletBinding()]
param(
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$LogPath = Join-Path $ScriptDir 'disabled_packages.log'

# Curated non-HUD packages for Samsung Galaxy S9 (SM-G960N / KR / Global).
# NEVER uninstalls system components; uses pm disable-user --user 0 only.
$TargetPackages = @(
    # Bixby / Samsung Home feeds
    'com.samsung.android.bixby.agent',
    'com.samsung.android.bixby.wakeup',
    'com.samsung.android.bixby.service',
    'com.samsung.android.bixby.plmsync',
    'com.samsung.android.bixby.agent.dummy',
    'com.samsung.android.bixbyvision.framework',
    'com.samsung.android.app.spage',
    'com.samsung.android.visionintelligence',

    # Samsung non-essential apps & cloud/payment services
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

    # Korean carrier (SKT / KT / LGU+) common preloads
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

    # Wired Android Auto / DriveLink (keep disabled on dedicated HUD phone)
    'com.google.android.projection.gearhead',
    'com.samsung.android.drivelink.stub',

    # Google & 3rd-party non-HUD apps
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
) | Select-Object -Unique

# Verify ADB device
$deviceLine = & adb devices 2>$null | Where-Object { $_ -match '^(\S+)\s+device$' } | Select-Object -First 1
if (-not $deviceLine) {
    Write-Host "[ERROR] No authorized ADB device found. Enable USB Debugging on S9 first." -ForegroundColor Red
    if ($DryRun) {
        Write-Host "[DRY-RUN] Would check and disable up to $($TargetPackages.Count) non-HUD packages." -ForegroundColor Yellow
        Write-Host "[DRY-RUN] Would apply Airplane Mode (Wi-Fi kept ON), 0x animations, max_cached_processes=2, screen_off_timeout=15000." -ForegroundColor Yellow
    }
    exit 2
}

$serial = ($deviceLine -split '\s+')[0]
Write-Host "=== Casper-S9-HUD Debloat & Tuning (Device: $serial | DryRun: $DryRun) ===" -ForegroundColor Cyan

# Fetch currently enabled packages so we only disable installed & enabled apps
$enabledSet = [System.Collections.Generic.HashSet[string]]::new()
& adb -s $serial shell pm list packages -e 2>$null | ForEach-Object {
    $pkg = "$_".Trim() -replace '^package:', ''
    if ($pkg -ne '') { [void]$enabledSet.Add($pkg) }
}

# Load existing rollback log to preserve previously disabled entries
$loggedSet = [System.Collections.Generic.HashSet[string]]::new()
if (Test-Path $LogPath) {
    Get-Content $LogPath | ForEach-Object {
        $line = $_.Trim()
        if ($line -ne '' -and -not $line.StartsWith('#')) { [void]$loggedSet.Add($line) }
    }
}

$disabledCount = 0
$skippedCount = 0
$failedCount = 0

Write-Host "`n[1/2] Disabling non-essential packages (pm disable-user --user 0)..." -ForegroundColor Yellow
foreach ($pkg in $TargetPackages) {
    if (-not $enabledSet.Contains($pkg)) {
        $skippedCount++
        continue
    }
    if ($DryRun) {
        Write-Host "  [DRY-RUN] disable: $pkg" -ForegroundColor Gray
        $disabledCount++
        continue
    }
    $out = (& adb -s $serial shell pm disable-user --user 0 $pkg 2>&1 | Out-String).Trim()
    if ($out -match 'disabled-user|new state: disabled') {
        Write-Host "  [OK] disabled: $pkg" -ForegroundColor Green
        [void]$loggedSet.Add($pkg)
        $disabledCount++
    } else {
        Write-Host "  [WARN] failed: $pkg ($out)" -ForegroundColor DarkYellow
        $failedCount++
    }
}

if (-not $DryRun -and $loggedSet.Count -gt 0) {
    $header = @(
        "# Casper-S9-HUD disabled package log (used by restore_s9.ps1)",
        "# Updated: $(Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz')",
        "# Serial: $serial"
    )
    $sorted = $loggedSet | Sort-Object
    Set-Content -Path $LogPath -Value ($header + $sorted) -Encoding UTF8
    Write-Host "  Rollback log saved: $LogPath ($($sorted.Count) packages)" -ForegroundColor Cyan
}

Write-Host "  Summary: $disabledCount disabled/planned, $skippedCount not installed or already disabled, $failedCount failed" -ForegroundColor Cyan

# System optimizations for ultra-low-latency HUD operation
$tuningCommands = @(
    @{ Desc = 'Keep Wi-Fi excluded from Airplane Mode'; Args = @('shell', 'settings', 'put', 'global', 'airplane_mode_radios', 'cell,bluetooth,nfc,wimax') },
    @{ Desc = 'Enable Airplane Mode'; Args = @('shell', 'settings', 'put', 'global', 'airplane_mode_on', '1') },
    @{ Desc = 'Broadcast Airplane Mode state'; Args = @('shell', 'am', 'broadcast', '-a', 'android.intent.action.AIRPLANE_MODE', '--ez', 'state', 'true') },
    @{ Desc = 'Force Wi-Fi ON'; Args = @('shell', 'svc', 'wifi', 'enable') },
    @{ Desc = 'Window animation scale 0x'; Args = @('shell', 'settings', 'put', 'global', 'window_animation_scale', '0') },
    @{ Desc = 'Transition animation scale 0x'; Args = @('shell', 'settings', 'put', 'global', 'transition_animation_scale', '0') },
    @{ Desc = 'Animator duration scale 0x'; Args = @('shell', 'settings', 'put', 'global', 'animator_duration_scale', '0') },
    @{ Desc = 'Limit background cached processes to 2'; Args = @('shell', 'settings', 'put', 'global', 'activity_manager_constants', 'max_cached_processes=2') },
    @{ Desc = 'Set screen off timeout to 15s (post-unplug sleep)'; Args = @('shell', 'settings', 'put', 'system', 'screen_off_timeout', '15000') },
    @{ Desc = 'Disable auto-brightness (manual HUD control)'; Args = @('shell', 'settings', 'put', 'system', 'screen_brightness_mode', '0') }
)

Write-Host "`n[2/2] Applying HUD system optimizations..." -ForegroundColor Yellow
foreach ($cmd in $tuningCommands) {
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

Write-Host "`nDone. Verify Wi-Fi stays connected to your Gen5W hotspot / PC router." -ForegroundColor Cyan
Write-Host "To undo everything later: .\scripts\restore_s9.ps1" -ForegroundColor Cyan
exit 0
