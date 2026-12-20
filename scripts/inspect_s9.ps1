#Requires -Version 5.1
<#
.SYNOPSIS
    Galaxy S9 (Casper-S9-HUD) ADB device inspection script.
.DESCRIPTION
    Queries model, Android version, build ID, display metrics, battery, Wi-Fi IP,
    and installed packages via ADB. If ADB is not authorized yet, logs Windows USB PnP
    diagnostics and prints instructions to enable USB Debugging.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = 'Continue'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$DocsDir = Join-Path $ProjectRoot 'docs'
New-Item -ItemType Directory -Force -Path $DocsDir | Out-Null

$ReportPath = Join-Path $DocsDir 'S9_DEVICE_REPORT.md'
$PkgSnapshotPath = Join-Path $DocsDir 'S9_PACKAGES_SNAPSHOT.txt'
$Now = Get-Date -Format 'yyyy-MM-dd HH:mm:ss zzz'

function Get-AdbDevices {
    $lines = & adb devices -l 2>&1
    $authorized = @()
    $unauthorized = @()
    $offline = @()
    foreach ($line in $lines) {
        $text = "$line".Trim()
        if ($text -eq '' -or $text -like 'List of devices*' -or $text -like '*daemon*') { continue }
        if ($text -match '^(\S+)\s+(device|unauthorized|offline)\b(.*)$') {
            $serial = $Matches[1]
            $state = $Matches[2]
            $extra = $Matches[3].Trim()
            if ($state -eq 'device') { $authorized += [pscustomobject]@{ Serial = $serial; State = $state; Extra = $extra } }
            elseif ($state -eq 'unauthorized') { $unauthorized += [pscustomobject]@{ Serial = $serial; State = $state; Extra = $extra } }
            elseif ($state -eq 'offline') { $offline += [pscustomobject]@{ Serial = $serial; State = $state; Extra = $extra } }
        }
    }
    return [pscustomobject]@{
        Raw = ($lines -join "`n")
        Authorized = $authorized
        Unauthorized = $unauthorized
        Offline = $offline
    }
}

Write-Host "=== Casper-S9-HUD: Galaxy S9 ADB Inspection ===" -ForegroundColor Cyan
$adbCmd = Get-Command adb -ErrorAction SilentlyContinue
if (-not $adbCmd) {
    Write-Host "[ERROR] adb not found in PATH." -ForegroundColor Red
    exit 1
}

$devInfo = Get-AdbDevices
Write-Host $devInfo.Raw

if ($devInfo.Authorized.Count -eq 0) {
    Write-Host ""
    Write-Host "[WARN] No authorized ADB device detected." -ForegroundColor Yellow

    $pnp = Get-PnpDevice -Status OK -ErrorAction SilentlyContinue |
        Where-Object { $_.InstanceId -match 'VID_04E8' } |
        Select-Object Class, FriendlyName, InstanceId

    $pnpText = if ($pnp) {
        ($pnp | Format-Table -AutoSize | Out-String).Trim()
    } else {
        "(No Samsung VID_04E8 USB devices with status OK)"
    }

    Write-Host "Connected Samsung USB devices (PnP):" -ForegroundColor Gray
    Write-Host $pnpText

    $stateNote = if ($devInfo.Unauthorized.Count -gt 0) {
        "ADB device detected but **unauthorized** ($($devInfo.Unauthorized[0].Serial)). Unlock the S9 screen and tap **Allow** on the USB Debugging prompt."
    } elseif ($devInfo.Offline.Count -gt 0) {
        "ADB device detected but **offline** ($($devInfo.Offline[0].Serial)). Reconnect the USB cable or run `adb kill-server && adb start-server`."
    } else {
        "Galaxy S9 is visible to Windows via USB (MTP/Modem mode), but **no ADB interface** is exposed yet because USB Debugging is disabled or not yet authorized."
    }

    $report = @"
# Galaxy S9 Device Inspection Report

- **Timestamp**: $Now
- **ADB Status**: NOT AUTHORIZED / NO ADB DEVICE

## Diagnosis
$stateNote

## Windows USB PnP (Samsung ``VID_04E8``)
````text
$pnpText
````

## How to Enable ADB on Galaxy S9
1. 설정(Settings) -> 휴대전화 정보(About phone) -> 소프트웨어 정보(Software information)
2. **빌드번호(Build number)** 7회 연속 탭 -> 개발자 모드 활성화
3. 설정 -> **개발자 옵션(Developer options)** -> **USB 디버깅(USB debugging)** ON
4. USB 연결 후 S9 화면 팝업에서 **"이 컴퓨터에서 항상 허용"** 체크 후 **허용(Allow)**
5. 다시 실행:
````powershell
.\scripts\inspect_s9.ps1
.\scripts\debloat_s9.ps1 -DryRun
.\scripts\debloat_s9.ps1
.\scripts\install_and_launch.ps1
````
"@
    Set-Content -Path $ReportPath -Value $report -Encoding UTF8
    Write-Host ""
    Write-Host "Diagnostic report saved to: $ReportPath" -ForegroundColor Yellow
    Write-Host "Enable USB Debugging on S9 and re-run .\scripts\inspect_s9.ps1" -ForegroundColor Yellow
    exit 2
}

$serial = $devInfo.Authorized[0].Serial
Write-Host "[OK] Inspecting device: $serial" -ForegroundColor Green

function Get-Prop([string]$name) {
    $val = (& adb -s $serial shell getprop $name 2>$null)
    if ($null -eq $val) { return '' }
    return "$val".Trim()
}

$model      = Get-Prop 'ro.product.model'
$brand      = Get-Prop 'ro.product.brand'
$device     = Get-Prop 'ro.product.device'
$hardware   = Get-Prop 'ro.hardware'
$chip       = Get-Prop 'ro.board.platform'
$androidVer = Get-Prop 'ro.build.version.release'
$sdkVer     = Get-Prop 'ro.build.version.sdk'
$displayId  = Get-Prop 'ro.build.display.id'
$buildId    = Get-Prop 'ro.build.id'
$oneUi      = Get-Prop 'ro.build.version.oneui'
$secPatch   = Get-Prop 'ro.build.version.security_patch'

$wmSize     = (& adb -s $serial shell wm size 2>$null | Out-String).Trim()
$wmDensity  = (& adb -s $serial shell wm density 2>$null | Out-String).Trim()
$batteryRaw = (& adb -s $serial shell dumpsys battery 2>$null | Out-String).Trim()
$wlanRaw    = (& adb -s $serial shell ip -f inet addr show wlan0 2>$null | Out-String).Trim()
$wlanIp     = if ($wlanRaw -match 'inet\s+(\d+\.\d+\.\d+\.\d+)/') { $Matches[1] } else { '(not connected)' }

$enabledPkgs = @(& adb -s $serial shell pm list packages -e 2>$null | ForEach-Object { "$_".Trim() -replace '^package:', '' } | Where-Object { $_ -ne '' } | Sort-Object)
$disabledPkgs = @(& adb -s $serial shell pm list packages -d 2>$null | ForEach-Object { "$_".Trim() -replace '^package:', '' } | Where-Object { $_ -ne '' } | Sort-Object)

$snapshotLines = @()
$snapshotLines += "# Casper-S9-HUD Package Snapshot"
$snapshotLines += "# Timestamp: $Now"
$snapshotLines += "# Serial: $serial | Model: $model | Android: $androidVer (API $sdkVer) | Build: $displayId"
$snapshotLines += ""
$snapshotLines += "## ENABLED PACKAGES ($($enabledPkgs.Count))"
$snapshotLines += $enabledPkgs
$snapshotLines += ""
$snapshotLines += "## DISABLED PACKAGES ($($disabledPkgs.Count))"
$snapshotLines += $disabledPkgs
Set-Content -Path $PkgSnapshotPath -Value ($snapshotLines -join "`r`n") -Encoding UTF8

$tempC = 'N/A'
$batPct = 'N/A'
if ($batteryRaw -match 'temperature:\s*(\d+)') {
    $tempC = ('{0:N1} C' -f ([double]$Matches[1] / 10.0))
}
if ($batteryRaw -match 'level:\s*(\d+)') {
    $batPct = "$($Matches[1])%"
}

$report = @"
# Galaxy S9 Device Inspection Report

- **Timestamp**: $Now
- **ADB Status**: CONNECTED (`$serial`)

## Hardware & Build Info
| Field | Value |
|---|---|
| Serial | `$serial` |
| Brand / Model | $brand / **$model** |
| Device / Hardware | `$device` / `$hardware` (`$chip`) |
| Android Version | **$androidVer** (API $sdkVer) |
| One UI Version | $oneUi |
| Build ID | `$buildId` |
| Display ID | `$displayId` |
| Security Patch | $secPatch |
| Resolution | `$wmSize` |
| Density | `$wmDensity` |
| Battery | $batPct / $tempC |
| Wi-Fi (`wlan0`) IP | `$wlanIp` |

## Battery Snapshot
````text
$batteryRaw
````

## Package Summary
- **Enabled packages**: $($enabledPkgs.Count)
- **Disabled packages**: $($disabledPkgs.Count)
- Full snapshot saved to: ``docs/S9_PACKAGES_SNAPSHOT.txt``

## Next Steps
1. Preview safe debloat: ``.\scripts\debloat_s9.ps1 -DryRun``
2. Apply debloat & HUD settings: ``.\scripts\debloat_s9.ps1``
3. Install & launch HUD APK: ``.\scripts\install_and_launch.ps1``
4. Test telemetry from PC: ``python tools\test_sender.py --host $wlanIp``
"@
Set-Content -Path $ReportPath -Value $report -Encoding UTF8

Write-Host ""
Write-Host "Model      : $brand $model ($device)" -ForegroundColor Green
Write-Host "Android    : $androidVer (API $sdkVer) / One UI $oneUi" -ForegroundColor Green
Write-Host "Build      : $displayId" -ForegroundColor Green
Write-Host "Display    : $wmSize | $wmDensity" -ForegroundColor Green
Write-Host "Battery    : $batPct / $tempC" -ForegroundColor Green
Write-Host "Wi-Fi IP   : $wlanIp" -ForegroundColor Green
Write-Host "Packages   : $($enabledPkgs.Count) enabled, $($disabledPkgs.Count) disabled" -ForegroundColor Green
Write-Host "Report     : $ReportPath" -ForegroundColor Cyan
Write-Host "Packages   : $PkgSnapshotPath" -ForegroundColor Cyan
exit 0
