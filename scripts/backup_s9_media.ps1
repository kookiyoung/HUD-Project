#Requires -Version 5.1
<#
.SYNOPSIS
    Backs up user media folders from the connected Galaxy S9 (SM-G960N) before bootloader unlock.
.DESCRIPTION
    Pulls /sdcard/DCIM, Pictures, Movies, Music, Download, and KakaoTalk into
    rooting\backup\<yyyyMMdd_HHmmss>\. Automatically selects the SM-G960N ADB device
    (ignoring emulators) unless -Serial is explicitly provided.
.PARAMETER Serial
    Optional ADB serial number of the target device.
#>
[CmdletBinding()]
param(
    [string]$Serial
)

$ErrorActionPreference = 'Continue'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$BackupBase = Join-Path $ProjectRoot 'rooting\backup'

function Resolve-S9Serial {
    param([string]$RequestedSerial)
    if ($RequestedSerial) {
        $check = & adb devices -l 2>$null | Where-Object { $_ -match "^$([regex]::Escape($RequestedSerial))\s+device(\s|$)" }
        if (-not $check) {
            throw "Requested ADB device '$RequestedSerial' is not connected or unauthorized."
        }
        return $RequestedSerial
    }

    $lines = & adb devices -l 2>$null | Where-Object { $_ -match '\s+device(\s|$)' }
    $s9Line = $lines | Where-Object { $_ -match 'model:SM_G960N' -or $_ -match 'product:starlteks' -or $_ -match 'device:starlteks' } | Select-Object -First 1
    if ($s9Line) {
        return ($s9Line -split '\s+')[0]
    }

    $physLine = $lines | Where-Object { $_ -notmatch '^emulator-' } | Select-Object -First 1
    if ($physLine) {
        $candidate = ($physLine -split '\s+')[0]
        Write-Warning "SM-G960N not matched explicitly; using first non-emulator device: $candidate"
        return $candidate
    }

    throw "No authorized physical Galaxy S9 ADB device found (emulators ignored)."
}

try {
    $TargetSerial = Resolve-S9Serial -RequestedSerial $Serial
} catch {
    Write-Host "[ERROR] $($_.Exception.Message)" -ForegroundColor Red
    exit 2
}

$Timestamp = Get-Date -Format 'yyyyMMdd_HHmmss'
$BackupDir = Join-Path $BackupBase $Timestamp
New-Item -ItemType Directory -Force -Path $BackupDir | Out-Null

Write-Host "=== Galaxy S9 Media Backup ===" -ForegroundColor Cyan
Write-Host "Device Serial : $TargetSerial"
Write-Host "Destination   : $BackupDir"
Write-Host ""

$Folders = @(
    '/sdcard/DCIM',
    '/sdcard/Pictures',
    '/sdcard/Movies',
    '/sdcard/Music',
    '/sdcard/Download',
    '/sdcard/KakaoTalk'
)

$BackedUp = 0
$Skipped = 0
$Failed = 0

foreach ($Remote in $Folders) {
    $Name = Split-Path -Leaf $Remote
    $ExistsOut = (& adb -s $TargetSerial shell "if [ -d '$Remote' ]; then ls -A '$Remote' 2>/dev/null | head -n 1; fi" 2>$null | Out-String).Trim()
    if (-not $ExistsOut) {
        Write-Host "[SKIP] $Remote (missing or empty)" -ForegroundColor DarkGray
        $Skipped++
        continue
    }

    $Dest = Join-Path $BackupDir $Name
    New-Item -ItemType Directory -Force -Path $Dest | Out-Null
    Write-Host "[PULL] $Remote -> $Dest ..." -ForegroundColor Yellow
    & adb -s $TargetSerial pull "$Remote/." "$Dest"
    if ($LASTEXITCODE -eq 0) {
        $BackedUp++
        Write-Host "  [OK] $Name backed up" -ForegroundColor Green
    } else {
        $Failed++
        Write-Host "  [FAIL] $Name pull returned exit code $LASTEXITCODE" -ForegroundColor Red
    }
}

Write-Host ""
Write-Host "=== Backup Summary ===" -ForegroundColor Cyan
Write-Host "Backed up : $BackedUp"
Write-Host "Skipped   : $Skipped"
Write-Host "Failed    : $Failed"
Write-Host "Location  : $BackupDir"

if ($Failed -gt 0) {
    exit 1
}
exit 0
