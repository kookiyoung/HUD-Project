#Requires -Version 5.1
<#
.SYNOPSIS
    Builds (optional), installs, grants HUD permissions, and launches Casper-S9-HUD on S9 via ADB.
#>
[CmdletBinding()]
param(
    [switch]$Build
)

$ErrorActionPreference = 'Continue'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$ApkPath = Join-Path $ProjectRoot 'app\build\outputs\apk\debug\app-debug.apk'

if ($Build -or -not (Test-Path $ApkPath)) {
    Write-Host "[1/4] Building debug APK (.\gradlew.bat assembleDebug)..." -ForegroundColor Yellow
    Push-Location $ProjectRoot
    try {
        & .\gradlew.bat assembleDebug
        if ($LASTEXITCODE -ne 0) {
            Write-Host "[ERROR] Gradle build failed." -ForegroundColor Red
            exit $LASTEXITCODE
        }
    } finally {
        Pop-Location
    }
}

$deviceLine = & adb devices 2>$null | Where-Object { $_ -match '^(\S+)\s+device$' } | Select-Object -First 1
if (-not $deviceLine) {
    Write-Host "[ERROR] No authorized ADB device found. Unlock S9 and allow USB Debugging." -ForegroundColor Red
    exit 2
}
$serial = ($deviceLine -split '\s+')[0]

Write-Host "[2/4] Installing APK to $serial..." -ForegroundColor Yellow
& adb -s $serial install -r $ApkPath
if ($LASTEXITCODE -ne 0) {
    Write-Host "[ERROR] adb install failed." -ForegroundColor Red
    exit $LASTEXITCODE
}

Write-Host "[3/4] Granting overlay & battery whitelist (non-root)..." -ForegroundColor Yellow
& adb -s $serial shell appops set com.casper.s9hud SYSTEM_ALERT_WINDOW allow 2>$null
& adb -s $serial shell dumpsys deviceidle whitelist +com.casper.s9hud 2>$null

Write-Host "[4/4] Launching com.casper.s9hud/.MainActivity..." -ForegroundColor Yellow
& adb -s $serial shell am start -n com.casper.s9hud/.MainActivity
Start-Sleep -Seconds 2

$wlanRaw = (& adb -s $serial shell ip -f inet addr show wlan0 2>$null | Out-String).Trim()
$wlanIp = if ($wlanRaw -match 'inet\s+(\d+\.\d+\.\d+\.\d+)/') { $Matches[1] } else { '<S9_WIFI_IP>' }

Write-Host ""
Write-Host "=== Casper-S9-HUD Installed & Launched ===" -ForegroundColor Green
Write-Host "S9 Wi-Fi IP : $wlanIp" -ForegroundColor Cyan
Write-Host "Test command: python tools\test_sender.py --host $wlanIp --hz 20 --inject-ooo" -ForegroundColor Cyan
exit 0
