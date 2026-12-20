#Requires -Version 5.1
<#
.SYNOPSIS
    Pushes and executes root/setup_acc_50.sh on a rooted Galaxy S9 via ADB.
#>
[CmdletBinding()]
param(
    [string]$Serial
)

$ErrorActionPreference = 'Stop'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ShPath = Join-Path $ScriptDir 'setup_acc_50.sh'
$RemoteTmp = '/data/local/tmp/setup_acc_50.sh'

if (-not (Test-Path $ShPath)) {
    Write-Host "[ERROR] Missing script: $ShPath" -ForegroundColor Red
    exit 1
}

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

$target = Resolve-TargetSerial $Serial
Write-Host "=== Casper-S9-HUD: Applying ACC 45-55% / 42C ($target) ===" -ForegroundColor Cyan

$suId = (& adb -s $target shell "su -c id 2>/dev/null" | Out-String).Trim()
if ($suId -notmatch 'uid=0\(root\)') {
    Write-Host "[ERROR] Root access denied or device is not rooted ($suId)." -ForegroundColor Red
    Write-Host "Run .\root\check_root_status.ps1 for rooting steps." -ForegroundColor Yellow
    exit 3
}

# Normalize CRLF -> LF before pushing so Android /system/bin/sh executes cleanly.
$content = [System.IO.File]::ReadAllText($ShPath) -replace "`r`n", "`n"
$localLf = [System.IO.Path]::GetTempFileName()
try {
    [System.IO.File]::WriteAllText($localLf, $content, (New-Object System.Text.UTF8Encoding($false)))
    & adb -s $target push $localLf $RemoteTmp | Out-Null
    & adb -s $target shell "chmod 755 $RemoteTmp && su -c 'sh $RemoteTmp'"
    $exitCode = $LASTEXITCODE
} finally {
    & adb -s $target shell "rm -f $RemoteTmp" 2>$null | Out-Null
    Remove-Item -Force -ErrorAction SilentlyContinue $localLf
}

exit $exitCode
