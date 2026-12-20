#Requires -Version 5.1
<#
.SYNOPSIS
    Checks root, Magisk, ACC charging controller, lpm auto-boot binary, and battery/VBUS status on Galaxy S9.
#>
[CmdletBinding()]
param(
    [string]$Serial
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

$target = Resolve-TargetSerial $Serial
Write-Host "=== Casper-S9-HUD: Root / ACC / LPM Status Check ($target) ===" -ForegroundColor Cyan

$model = (& adb -s $target shell getprop ro.product.model 2>$null | Out-String).Trim()
$androidVer = (& adb -s $target shell getprop ro.build.version.release 2>$null | Out-String).Trim()
$buildId = (& adb -s $target shell getprop ro.build.display.id 2>$null | Out-String).Trim()
$fingerprint = (& adb -s $target shell getprop ro.build.fingerprint 2>$null | Out-String).Trim()

Write-Host ""
Write-Host "[Device]" -ForegroundColor Yellow
Write-Host "  Model       : $model"
Write-Host "  Android     : $androidVer"
Write-Host "  Build ID    : $buildId"
Write-Host "  Fingerprint : $fingerprint"

$suPath = (& adb -s $target shell "which su 2>/dev/null" | Out-String).Trim()
$suVer = (& adb -s $target shell "su -v 2>/dev/null" | Out-String).Trim()
$suId = (& adb -s $target shell "su -c id 2>/dev/null" | Out-String).Trim()
$isRooted = ($suId -match 'uid=0\(root\)')

Write-Host ""
Write-Host "[Root / Magisk]" -ForegroundColor Yellow
Write-Host "  su path     : $(if ($suPath) { $suPath } else { 'NOT FOUND' })"
Write-Host "  su version  : $(if ($suVer) { $suVer } else { 'N/A' })"
Write-Host "  su -c id    : $(if ($suId) { $suId } else { 'DENIED / NON-ROOT' })"

if ($isRooted) {
    $probeSh = @'
echo "__MODULES__"
ls -1 /data/adb/modules 2>/dev/null || echo "(none)"
echo "__ACC_MOD__"
if [ -d /data/adb/modules/acc ]; then
    echo "INSTALLED"
    [ -f /data/adb/modules/acc/disable ] && echo "DISABLED" || echo "ENABLED"
else
    echo "NOT_INSTALLED"
fi
echo "__ACC_DAEMON__"
if [ -x /sbin/acc ]; then /sbin/acc -D 2>&1; else echo "acc CLI not found"; fi
echo "__ACC_CONF__"
if [ -f /data/adb/vr25/acc-data/config.txt ]; then
    grep -E '^(capacity|temperature|prioritizeBattIdleMode|chargingSwitch)=' /data/adb/vr25/acc-data/config.txt 2>/dev/null
else
    echo "config.txt not found"
fi
echo "__LPM__"
ls -la /system/bin/lpm /system/bin/lpm.bak /vendor/bin/lpm 2>&1
if [ -f /system/bin/lpm ] && grep -q CASPER_S9_HUD_AUTOBOOT /system/bin/lpm 2>/dev/null; then
    echo "LPM_PATCH=AUTOBOOT_INSTALLED"
else
    echo "LPM_PATCH=STOCK"
fi
'@ -replace "`r`n", "`n"

    $accProbe = ($probeSh | & adb -s $target shell "su -c sh" 2>&1 | Out-String).Trim()

    $section = ''
    $modules = @()
    $accMod = @()
    $accDaemon = @()
    $accConf = @()
    $lpmInfo = @()

    foreach ($line in ($accProbe -split "`r?`n")) {
        $t = $line.Trim()
        switch ($t) {
            '__MODULES__'    { $section = 'modules'; continue }
            '__ACC_MOD__'    { $section = 'acc_mod'; continue }
            '__ACC_DAEMON__' { $section = 'acc_daemon'; continue }
            '__ACC_CONF__'   { $section = 'acc_conf'; continue }
            '__LPM__'        { $section = 'lpm'; continue }
        }
        if ($t -eq '') { continue }
        switch ($section) {
            'modules'    { $modules += $t }
            'acc_mod'    { $accMod += $t }
            'acc_daemon' { $accDaemon += $t }
            'acc_conf'   { $accConf += $t }
            'lpm'        { $lpmInfo += $t }
        }
    }

    Write-Host "  Modules     : $($modules -join ', ')"
    Write-Host ""
    Write-Host "[ACC Module]" -ForegroundColor Yellow
    Write-Host "  Module      : $($accMod -join ' / ')"
    Write-Host "  Daemon      : $($accDaemon -join ' ')"
    if ($accConf.Count -gt 0) {
        foreach ($c in $accConf) { Write-Host "  Config      : $c" }
    }

    Write-Host ""
    Write-Host "[LPM Auto-Boot]" -ForegroundColor Yellow
    foreach ($l in $lpmInfo) { Write-Host "  $l" }

    Write-Host ""
    Write-Host "[Battery / VBUS / ACC Live]" -ForegroundColor Yellow
    $battRaw = (& adb -s $target shell "dumpsys battery | grep -E 'AC powered|USB powered|status:|level:|temperature:'; echo -n '  vbus_value: '; cat /sys/class/sec/switch/vbus_value 2>/dev/null || echo 'N/A'" | Out-String).Trim()
    foreach ($b in ($battRaw -split "`r?`n")) { Write-Host "  $($b.Trim())" }

    $accLive = ("/sbin/acc -i 2>/dev/null | grep -E '^[[:space:]]*(CAPACITY|STATUS|CURRENT_NOW|VOLTAGE_NOW|POWER_NOW|TEMP)=' | head -n 10`n" | & adb -s $target shell "su -c sh" 2>$null | Out-String).Trim()
    if ($accLive) {
        Write-Host "  --- acc -i ---" -ForegroundColor Gray
        foreach ($a in ($accLive -split "`r?`n")) { Write-Host "  $($a.Trim())" }
    }
    exit 0
} else {
    Write-Host ""
    Write-Host "[Battery / VBUS]" -ForegroundColor Yellow
    $battRaw = (& adb -s $target shell "dumpsys battery | grep -E 'AC powered|USB powered|status:|level:|temperature:'; echo -n '  vbus_value: '; cat /sys/class/sec/switch/vbus_value 2>/dev/null || echo 'N/A'" | Out-String).Trim()
    foreach ($b in ($battRaw -split "`r?`n")) { Write-Host "  $($b.Trim())" }

    Write-Host ""
    Write-Host "[Non-Root Notice]" -ForegroundColor Red
    Write-Host "  이 기기는 현재 비루팅 상태입니다. 45~55% 충전 제한(ACC) 및 자동 부팅(lpm)을 적용하려면"
    Write-Host "  SM-G960N (Android 10, QP1A.190711.020.G960NKSU5FVG2) 기준 Magisk 루팅이 필요합니다:"
    Write-Host "  1. 동일 펌웨어(G960NKSU5FVG2 / starlteks) AP tar 파일 확보"
    Write-Host "  2. 개발자 옵션에서 OEM 잠금 해제 + 다운로드 모드 부트로더 잠금 해제 (데이터 초기화)"
    Write-Host "  3. Magisk 앱으로 AP 파일 패치 후 Odin으로 AP 슬롯 플래시"
    Write-Host "  4. Magisk에서 ACC(Advanced Charging Controller) 모듈 설치 후 재부팅"
    Write-Host "  5. .\root\setup_acc_50.ps1 실행으로 45~55% / 42°C 충전 제한 적용"
    exit 1
}
