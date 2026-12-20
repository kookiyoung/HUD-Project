#Requires -Version 5.1
<#
.SYNOPSIS
    Pre-flight check for Galaxy S9 (SM-G960N) Magisk + ACC rooting preparation.
.DESCRIPTION
    Checks the connected SM-G960N device properties (ignoring emulators), PC tools/drivers,
    and staging files under rooting\. Prints [OK], [TODO], or [WARN] items.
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
$RootingDir = Join-Path $ProjectRoot 'rooting'
$ExpectedOdinSha256 = '5445D26F2E089E635A1EEBD826BFF916A0264FB581937DB4DE6D6DBD332B4264'

function Write-Status {
    param(
        [ValidateSet('OK', 'TODO', 'WARN', 'INFO')]
        [string]$Level,
        [string]$Message
    )
    $color = switch ($Level) {
        'OK'   { 'Green' }
        'TODO' { 'Yellow' }
        'WARN' { 'Red' }
        'INFO' { 'Cyan' }
    }
    Write-Host ("[{0,-4}] {1}" -f $Level, $Message) -ForegroundColor $color
}

function Find-S9Serial {
    param([string]$RequestedSerial)
    $lines = & adb devices -l 2>$null | Where-Object { $_ -match '\s+device(\s|$)' }
    if (-not $lines) { return $null }

    if ($RequestedSerial) {
        $match = $lines | Where-Object { $_ -match "^$([regex]::Escape($RequestedSerial))\s+device(\s|$)" } | Select-Object -First 1
        if ($match) { return $RequestedSerial }
        return $null
    }

    $s9Line = $lines | Where-Object { $_ -match 'model:SM_G960N' -or $_ -match 'product:starlteks' -or $_ -match 'device:starlteks' } | Select-Object -First 1
    if ($s9Line) { return ($s9Line -split '\s+')[0] }

    $physLine = $lines | Where-Object { $_ -notmatch '^emulator-' } | Select-Object -First 1
    if ($physLine) { return ($physLine -split '\s+')[0] }

    return $null
}

function Get-DeviceProp {
    param([string]$DevSerial, [string]$Prop)
    return (& adb -s $DevSerial shell "getprop $Prop" 2>$null | Out-String).Trim()
}

Write-Host "=== Galaxy S9 (SM-G960N) Rooting Prep Check ===" -ForegroundColor Cyan
Write-Host "Project Root : $ProjectRoot"
Write-Host ""

# 1. PC Tools & Drivers
Write-Host "--- 1. PC Prerequisites ---" -ForegroundColor White

$adbCmd = Get-Command adb -ErrorAction SilentlyContinue
if ($adbCmd) {
    Write-Status 'OK' "adb found: $($adbCmd.Source)"
} else {
    Write-Status 'WARN' "adb not found in PATH"
}

$samsungDriver = Get-ItemProperty `
    'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*', `
    'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*' `
    -ErrorAction SilentlyContinue |
    Where-Object { $_.DisplayName -match 'Samsung USB Driver' } |
    Select-Object -First 1
if ($samsungDriver) {
    Write-Status 'OK' "Samsung USB Driver installed: $($samsungDriver.DisplayName) $($samsungDriver.DisplayVersion)"
} else {
    Write-Status 'TODO' "Samsung USB Driver not detected in registry"
}

$sevenZip = Get-ItemProperty `
    'HKLM:\SOFTWARE\Microsoft\Windows\CurrentVersion\Uninstall\*', `
    'HKLM:\SOFTWARE\WOW6432Node\Microsoft\Windows\CurrentVersion\Uninstall\*' `
    -ErrorAction SilentlyContinue |
    Where-Object { $_.DisplayName -match '7-Zip' } |
    Select-Object -First 1
if ($sevenZip) {
    Write-Status 'OK' "7-Zip installed: $($sevenZip.DisplayName) $($sevenZip.DisplayVersion)"
} elseif (Get-Command 7z -ErrorAction SilentlyContinue) {
    Write-Status 'OK' "7z found in PATH"
} else {
    Write-Status 'TODO' "7-Zip not detected (useful for extracting .tar.md5 / firmware archives)"
}

Write-Host ""

# 2. Connected Device Status
Write-Host "--- 2. Connected Galaxy S9 Device ---" -ForegroundColor White
$allDevices = & adb devices -l 2>$null | Where-Object { $_ -match '\s+device(\s|$)' }
$emulatorCount = ($allDevices | Where-Object { $_ -match '^emulator-' } | Measure-Object).Count
if ($emulatorCount -gt 0) {
    Write-Status 'INFO' "Detected $emulatorCount emulator(s) - ignored by this script"
}

$TargetSerial = Find-S9Serial -RequestedSerial $Serial
if (-not $TargetSerial) {
    Write-Status 'TODO' "SM-G960N not connected or USB debugging unauthorized"
} else {
    $model = Get-DeviceProp $TargetSerial 'ro.product.model'
    $device = Get-DeviceProp $TargetSerial 'ro.product.device'
    $pda = Get-DeviceProp $TargetSerial 'ro.build.PDA'
    $csc = Get-DeviceProp $TargetSerial 'ro.csc.sales_code'
    $cp = Get-DeviceProp $TargetSerial 'gsm.version.baseband'
    $androidVer = Get-DeviceProp $TargetSerial 'ro.build.version.release'
    $sdk = Get-DeviceProp $TargetSerial 'ro.build.version.sdk'
    $patch = Get-DeviceProp $TargetSerial 'ro.build.version.security_patch'
    $flashLocked = Get-DeviceProp $TargetSerial 'ro.boot.flash.locked'
    $oemSupported = Get-DeviceProp $TargetSerial 'ro.oem_unlock_supported'
    $oemAllowed = Get-DeviceProp $TargetSerial 'sys.oem_unlock_allowed'
    $warrantyBit = Get-DeviceProp $TargetSerial 'ro.boot.warranty_bit'

    Write-Status 'OK' "Device connected: $model ($device) | serial=$TargetSerial"
    Write-Status 'INFO' "Firmware: PDA=$pda | CP=$cp | CSC=$csc | Android $androidVer (API $sdk, patch $patch)"

    # Battery level
    $battDump = (& adb -s $TargetSerial shell 'dumpsys battery' 2>$null | Out-String)
    if ($battDump -match 'level:\s*(\d+)') {
        $battLevel = [int]$Matches[1]
        if ($battLevel -ge 60) {
            Write-Status 'OK' "Battery level: $battLevel% (>= 60% recommended)"
        } else {
            Write-Status 'WARN' "Battery level: $battLevel% (charge to >= 60% before flashing)"
        }
    }

    # Bootloader & OEM unlock state
    if ($oemSupported -eq '1') {
        Write-Status 'OK' "OEM unlock supported (ro.oem_unlock_supported=1)"
    } else {
        Write-Status 'WARN' "OEM unlock support flag is '$oemSupported' (expected 1)"
    }

    if ($flashLocked -eq '0') {
        Write-Status 'OK' "Bootloader UNLOCKED (ro.boot.flash.locked=0)"
    } elseif ($flashLocked -eq '1') {
        Write-Status 'TODO' "Bootloader LOCKED (ro.boot.flash.locked=1)"
    } else {
        Write-Status 'INFO' "Bootloader lock state: '$flashLocked'"
    }

    if ($oemAllowed -eq '1') {
        Write-Status 'OK' "OEM Unlock toggle is ON (sys.oem_unlock_allowed=1)"
    } else {
        Write-Status 'TODO' "OEM Unlock toggle is OFF (sys.oem_unlock_allowed=$oemAllowed) - enable in Developer options before unlocking"
    }

    if ($warrantyBit -eq '0') {
        Write-Status 'INFO' "Knox Warranty Bit: 0x0 (untripped - unlocking/flashing custom AP will permanently trip to 0x1)"
    } else {
        Write-Status 'INFO' "Knox Warranty Bit: 0x$warrantyBit (already tripped)"
    }

    # Accounts / FRP check
    $accounts = (& adb -s $TargetSerial shell "dumpsys account | grep -E 'Account \{'" 2>$null | Out-String).Trim()
    if (-not $accounts) {
        Write-Status 'OK' "No signed-in accounts detected (low FRP risk)"
    } else {
        $acctCount = ($accounts -split "`n" | Where-Object { $_.Trim() }).Count
        Write-Status 'WARN' "$acctCount account(s) signed in - consider removing Google/Samsung accounts before reset to avoid FRP"
    }

    # Magisk app check
    $magiskPkg = (& adb -s $TargetSerial shell 'pm list packages com.topjohnwu.magisk' 2>$null | Out-String).Trim()
    if ($magiskPkg -match 'package:com.topjohnwu.magisk') {
        Write-Status 'OK' "Magisk app installed on device"
    } else {
        Write-Status 'TODO' "Magisk app NOT installed on device (install rooting\packages\Magisk-*.apk)"
    }

    # Root check
    $suId = (& adb -s $TargetSerial shell 'su -c id' 2>$null | Out-String).Trim()
    if ($suId -match 'uid=0\(root\)') {
        Write-Status 'OK' "Root access active: $suId"
    } else {
        Write-Status 'INFO' "Device is currently non-root"
    }
}

Write-Host ""

# 3. Staging Files under rooting\
Write-Host "--- 3. Staging Files (rooting\) ---" -ForegroundColor White

$pkgDir = Join-Path $RootingDir 'packages'
$toolsDir = Join-Path $RootingDir 'tools'
$fwDir = Join-Path $RootingDir 'firmware'

$magiskApk = Get-ChildItem -Path $pkgDir -Filter 'Magisk-*.apk' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($magiskApk) {
    Write-Status 'OK' "Magisk APK: $($magiskApk.Name) ($([math]::Round($magiskApk.Length / 1MB, 2)) MB)"
} else {
    Write-Status 'TODO' "Missing Magisk-*.apk in rooting\packages\"
}

$accZip = Get-ChildItem -Path $pkgDir -Filter 'acc_*.zip' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if ($accZip) {
    Write-Status 'OK' "ACC module zip: $($accZip.Name) ($([math]::Round($accZip.Length / 1KB, 1)) KB)"
} else {
    Write-Status 'TODO' "Missing acc_*.zip in rooting\packages\"
}

$bifrostExe = Get-ChildItem -Path $toolsDir -Recurse -Filter '*Bifrost*.exe' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($bifrostExe) {
    Write-Status 'OK' "Bifrost executable: $($bifrostExe.FullName.Substring($ProjectRoot.Length + 1))"
} else {
    $bifrostZip = Get-ChildItem -Path $toolsDir -Filter 'bifrost*windows*.zip' -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($bifrostZip) {
        Write-Status 'TODO' "Bifrost zip present ($($bifrostZip.Name)) but not extracted to rooting\tools\Bifrost\"
    } else {
        Write-Status 'TODO' "Missing Bifrost in rooting\tools\"
    }
}

$odinExe = Get-ChildItem -Path $toolsDir -Recurse -Filter 'Odin3*.exe' -ErrorAction SilentlyContinue | Select-Object -First 1
$odinZip = Get-ChildItem -Path $toolsDir -Recurse -Filter 'Odin3*.zip' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($odinZip) {
    $hash = (Get-FileHash -Path $odinZip.FullName -Algorithm SHA256).Hash.ToUpperInvariant()
    if ($hash -eq $ExpectedOdinSha256) {
        Write-Status 'OK' "Odin3 archive SHA-256 VERIFIED: $($odinZip.Name)"
    } else {
        Write-Status 'WARN' "Odin3 archive SHA-256 MISMATCH ($($odinZip.Name)): $hash"
        Write-Status 'INFO' "Expected Odin3_v3.14.4.zip SHA-256: $ExpectedOdinSha256"
    }
}
if ($odinExe) {
    Write-Status 'OK' "Odin3 executable: $($odinExe.FullName.Substring($ProjectRoot.Length + 1))"
} elseif (-not $odinZip) {
    Write-Status 'TODO' "Download Odin3_v3.14.4.zip into rooting\tools\Odin3\ (expected SHA-256: $ExpectedOdinSha256)"
}

# Stock firmware tars
foreach ($slot in @('BL', 'AP', 'CP', 'CSC')) {
    $fwFile = Get-ChildItem -Path $fwDir -Recurse -File -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -match "^${slot}_.*\.tar(\.md5)?$" } |
        Select-Object -First 1
    if ($fwFile) {
        Write-Status 'OK' "Stock firmware $slot`: $($fwFile.Name) ($([math]::Round($fwFile.Length / 1MB, 1)) MB)"
    } else {
        Write-Status 'TODO' "Missing stock firmware ${slot}_*.tar.md5 in rooting\firmware\ (download SM-G960N / KOO via Bifrost)"
    }
}

$patchedTar = Get-ChildItem -Path $fwDir -Recurse -File -Filter 'magisk_patched*.tar' -ErrorAction SilentlyContinue | Select-Object -First 1
if ($patchedTar) {
    Write-Status 'OK' "Patched AP tar: $($patchedTar.Name) ($([math]::Round($patchedTar.Length / 1MB, 1)) MB)"
} else {
    Write-Status 'TODO' "Missing magisk_patched*.tar in rooting\firmware\ (patch AP in Magisk app, then adb pull)"
}

# Backup folder info
$backupDir = Join-Path $RootingDir 'backup'
$backups = Get-ChildItem -Path $backupDir -Directory -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending
if ($backups) {
    Write-Status 'OK' "Latest media backup: $($backups[0].Name)"
} else {
    Write-Status 'INFO' "No local media backup yet (optional: run .\scripts\backup_s9_media.ps1)"
}

Write-Host ""
Write-Host "Guide: docs\ROOTING_GUIDE_SM_G960N.md" -ForegroundColor Cyan
exit 0
