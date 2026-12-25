#Requires -Version 5.1
<#
.SYNOPSIS
    Post-root setup helper for Galaxy S9 (SM-G960N) running Casper-S9-HUD with Magisk + ACC.
.DESCRIPTION
    Verifies root access (su -c id) on the connected SM-G960N (ignoring emulators).
    Supports installing and configuring ACC (Advanced Charging Controller), running HUD
    debloat, and installing the Casper-S9-HUD APK.
.PARAMETER Serial
    Optional ADB serial number of the target device.
.PARAMETER InstallAcc
    Push and install rooting\packages\acc_*.zip via Magisk CLI (requires reboot after install).
.PARAMETER ConfigureAcc
    Apply recommended in-car charging limits (pc=50, rc=40, cc=45, sc=10, mt=42, rt=37,
    dp=-, allow_idle_above_pcap=false, prioritize_batt_idle_mode=false, batt_slate_mode) and print `acc -i` and `acc -t`.
.PARAMETER SkipDebloat
    Skip running debloat_s9.ps1 during default mode.
.PARAMETER SkipHudInstall
    Skip running install_and_launch.ps1 during default mode.
#>
[CmdletBinding()]
param(
    [string]$Serial,
    [switch]$InstallAcc,
    [switch]$ConfigureAcc,
    [switch]$SkipDebloat,
    [switch]$SkipHudInstall
)

$ErrorActionPreference = 'Continue'
$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$ProjectRoot = Split-Path -Parent $ScriptDir
$PkgDir = Join-Path $ProjectRoot 'rooting\packages'

function Resolve-S9Serial {
    param([string]$RequestedSerial)
    $lines = & adb devices -l 2>$null | Where-Object { $_ -match '\s+device(\s|$)' }
    if ($RequestedSerial) {
        $match = $lines | Where-Object { $_ -match "^$([regex]::Escape($RequestedSerial))\s+device(\s|$)" } | Select-Object -First 1
        if (-not $match) {
            throw "Requested ADB device '$RequestedSerial' is not connected or unauthorized."
        }
        return $RequestedSerial
    }

    $s9Line = $lines | Where-Object { $_ -match 'model:SM_G960N' -or $_ -match 'product:starlteks' -or $_ -match 'device:starlteks' } | Select-Object -First 1
    if ($s9Line) { return ($s9Line -split '\s+')[0] }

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

Write-Host "=== Galaxy S9 Post-Root HUD Setup ($TargetSerial) ===" -ForegroundColor Cyan

# Verify root access first
$suId = (& adb -s $TargetSerial shell 'su -c id' 2>$null | Out-String).Trim()
if ($suId -notmatch 'uid=0\(root\)') {
    Write-Host "[ERROR] Device $TargetSerial does not grant root via 'su -c id' yet." -ForegroundColor Red
    Write-Host "Output: $suId" -ForegroundColor DarkGray
    Write-Host "Finish Magisk flashing and grant ADB Shell superuser access in the Magisk app first." -ForegroundColor Yellow
    exit 3
}
Write-Host "[OK] Root confirmed: $suId" -ForegroundColor Green

$defaultMode = (-not $InstallAcc -and -not $ConfigureAcc)

# Check if emulator is running (existing debloat_s9.ps1 / install_and_launch.ps1 pick first adb device)
function Assert-NoAmbiguousEmulator {
    $firstLine = & adb devices 2>$null | Where-Object { $_ -match '^(\S+)\s+device$' } | Select-Object -First 1
    if ($firstLine) {
        $firstSerial = ($firstLine -split '\s+')[0]
        if ($firstSerial -ne $TargetSerial) {
            Write-Warning "First ADB device is '$firstSerial' (not '$TargetSerial'). Existing scripts (debloat_s9.ps1 / install_and_launch.ps1) select the first device. Stop emulators or run them directly with ANDROID_SERIAL=$TargetSerial."
            $env:ANDROID_SERIAL = $TargetSerial
            Write-Host "[INFO] Set ANDROID_SERIAL=$TargetSerial for child script calls." -ForegroundColor Cyan
        }
    }
}

# ACC Installation
if ($InstallAcc -or $defaultMode) {
    $accInstalled = (& adb -s $TargetSerial shell "su -c 'if [ -d /data/adb/modules/acc ]; then echo YES; else echo NO; fi'" 2>$null | Out-String).Trim()
    if ($accInstalled -eq 'YES' -and -not $InstallAcc) {
        Write-Host "[OK] ACC Magisk module already present in /data/adb/modules/acc" -ForegroundColor Green
    } else {
        $accZip = Get-ChildItem -Path $PkgDir -Filter 'acc_*.zip' -ErrorAction SilentlyContinue | Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $accZip) {
            Write-Host "[ERROR] No acc_*.zip found in $PkgDir" -ForegroundColor Red
            exit 4
        }
        Write-Host "[STEP] Pushing $($accZip.Name) to /data/local/tmp/acc.zip..." -ForegroundColor Yellow
        & adb -s $TargetSerial push $accZip.FullName '/data/local/tmp/acc.zip'
        if ($LASTEXITCODE -ne 0) {
            Write-Host "[ERROR] adb push failed." -ForegroundColor Red
            exit $LASTEXITCODE
        }
        Write-Host "[STEP] Installing ACC via Magisk CLI..." -ForegroundColor Yellow
        & adb -s $TargetSerial shell "su -c 'magisk --install-module /data/local/tmp/acc.zip'"
        if ($LASTEXITCODE -ne 0) {
            Write-Host "[ERROR] magisk --install-module failed." -ForegroundColor Red
            exit $LASTEXITCODE
        }
        & adb -s $TargetSerial shell "rm -f /data/local/tmp/acc.zip" 2>$null
        Write-Host "[OK] ACC installed. REBOOT the S9 before running -ConfigureAcc!" -ForegroundColor Green
    }
}

# ACC Configuration
if ($ConfigureAcc) {
    Write-Host "[STEP] Applying recommended HUD ACC settings..." -ForegroundColor Yellow
    $accCheck = (& adb -s $TargetSerial shell "su -c 'command -v acc || ls /dev/.vr25/acc/acc.sh /data/adb/vr25/acc/acc.sh 2>/dev/null'" 2>$null | Out-String).Trim()
    if (-not $accCheck) {
        Write-Host "[ERROR] acc command not active yet. Run with -InstallAcc and reboot first." -ForegroundColor Red
        exit 5
    }
    $accCmd = "if command -v acc >/dev/null 2>&1; then ACC=acc; else ACC=/dev/.vr25/acc/acc.sh; fi"
    & adb -s $TargetSerial shell "su -c '$accCmd; `$ACC -s pc=50 rc=40 cc=45 sc=10 mt=42 rt=37; `$ACC -s dp=- allow_idle_above_pcap=false prioritize_batt_idle_mode=false; `$ACC -s s=\"battery/batt_slate_mode 0 1\"'"
    if ($LASTEXITCODE -ne 0) {
        Write-Host "[WARN] ACC core configuration returned non-zero exit code $LASTEXITCODE" -ForegroundColor Yellow
    }

    # Check live battery state before calling mcc=500 / acc -t (which block waiting for active charging)
    $battDump = (& adb -s $TargetSerial shell 'dumpsys battery' 2>$null | Out-String)
    $battLevel = -1
    $battStatus = -1
    if ($battDump -match '(?m)^\s*level:\s*(\d+)') { $battLevel = [int]$Matches[1] }
    if ($battDump -match '(?m)^\s*status:\s*(\d+)') { $battStatus = [int]$Matches[1] }

    if ($battStatus -eq 2 -and $battLevel -ge 0 -and $battLevel -lt 95) {
        Write-Host "[STEP] Battery is actively charging (level=$battLevel%, status=$battStatus); applying mcc=500 and running acc -t..." -ForegroundColor Yellow
        & adb -s $TargetSerial shell "su -c '$accCmd; `$ACC -s mcc=500'"
        Write-Host ""
        Write-Host "--- acc -t (charging switch test) ---" -ForegroundColor Cyan
        & adb -s $TargetSerial shell "su -c '$accCmd; `$ACC -t'"
    } else {
        Write-Host "[INFO] Battery is currently full/not actively charging (level=$battLevel%, status=$battStatus)." -ForegroundColor Cyan
        Write-Host "[INFO] Skipping mcc=500 and acc -t to avoid blocking. Re-run -ConfigureAcc once battery drops below 60% and starts charging." -ForegroundColor Cyan
    }

    Write-Host ""
    Write-Host "--- acc -D & config summary ---" -ForegroundColor Cyan
    & adb -s $TargetSerial shell "su -c '$accCmd; `$ACC -D'"
    $accCfg = (& adb -s $TargetSerial shell "su -c 'cat /data/adb/vr25/acc-data/config.txt'" 2>$null)
    $accCfg | Where-Object { $_ -match '^(capacity|temperature|prioritizeBattIdleMode|maxChargingCurrent|chargingSwitch)=' } | ForEach-Object { Write-Host $_ }
    Write-Host ""
    Write-Host "--- acc -i ---" -ForegroundColor Cyan
    & adb -s $TargetSerial shell "su -c '$accCmd; `$ACC -i'"
    Write-Host "[OK] ACC configuration completed. Prefer a switch with idleMode: true if available." -ForegroundColor Green
}

# Default mode: debloat + HUD install
if ($defaultMode) {
    if (-not $SkipDebloat) {
        $debloatScript = Join-Path $ScriptDir 'debloat_s9.ps1'
        if (Test-Path $debloatScript) {
            Assert-NoAmbiguousEmulator
            Write-Host "[STEP] Running debloat_s9.ps1..." -ForegroundColor Yellow
            & $debloatScript
        } else {
            Write-Warning "debloat_s9.ps1 not found."
        }
    }
    if (-not $SkipHudInstall) {
        $installScript = Join-Path $ScriptDir 'install_and_launch.ps1'
        if (Test-Path $installScript) {
            Assert-NoAmbiguousEmulator
            Write-Host "[STEP] Running install_and_launch.ps1..." -ForegroundColor Yellow
            & $installScript
        } else {
            Write-Warning "install_and_launch.ps1 not found."
        }
    }
    Write-Host ""
    Write-Host "Next step (after rebooting for ACC): .\scripts\setup_s9_root_hud.ps1 -ConfigureAcc" -ForegroundColor Cyan
}

exit 0
