#Requires -Version 5.1
<#
.SYNOPSIS
    Emulator-only byte-exact L2 raw frame relay: Gen5W Emulator -> PC COM port -> Real Galaxy S9 (/dev/ttyGS0).
.DESCRIPTION
    Zero network sockets, zero AOA, zero changes to S9 Magisk boot scripts or persist.sys.usb.config.
    Only active while this script is running (creates emu-bridge.on marker on emulator and removes it on exit).
#>
param(
    [string]$EmuSerial = "emulator-5554",
    [string]$S9Serial = "2311e334f60c7ece",
    [string]$ComPort = "",
    [switch]$AutoEnableS9
)

$ErrorActionPreference = "Stop"

function Resolve-SamsungComPort([string]$Preferred) {
    if ($Preferred) { return $Preferred }
    $ports = Get-CimInstance Win32_SerialPort -ErrorAction SilentlyContinue |
        Where-Object { $_.PNPDeviceID -match "VID_04E8" -or $_.Name -match "SAMSUNG" }
    $first = $ports | Select-Object -First 1
    if ($first) { return $first.DeviceID }
    throw "No Samsung USB Modem COM port (VID_04E8) found. Pass -ComPort explicitly."
}

$portName = Resolve-SamsungComPort $ComPort
$emuState = (& adb -s $EmuSerial get-state 2>$null)
if ($emuState -ne "device") {
    throw "Emulator '$EmuSerial' is not online (state='$emuState')."
}

if ($AutoEnableS9) {
    & adb -s $S9Serial shell am start -n com.casper.s9hud/.MainActivity | Out-Null
    Start-Sleep -Milliseconds 1200
    & adb -s $S9Serial shell uiautomator dump /sdcard/hud_br_chk.xml | Out-Null
    $xml = & adb -s $S9Serial shell cat /sdcard/hud_br_chk.xml
    if ($xml -match "USB: OFF") {
        & adb -s $S9Serial shell input tap 867 975
        Start-Sleep -Milliseconds 1200
    } elseif ($xml -notmatch "USB: ttyGS0") {
        # Control bar hidden: tap center to show, then tap USB button
        & adb -s $S9Serial shell input tap 1038 540
        Start-Sleep -Milliseconds 400
        & adb -s $S9Serial shell uiautomator dump /sdcard/hud_br_chk2.xml | Out-Null
        $xml2 = & adb -s $S9Serial shell cat /sdcard/hud_br_chk2.xml
        if ($xml2 -match "USB: OFF") {
            & adb -s $S9Serial shell input tap 867 975
            Start-Sleep -Milliseconds 1200
        }
    }
}

$markPath = "/data/data/casper.ev.open.app/files/emu-bridge.on"
& adb -s $EmuSerial shell "touch $markPath" | Out-Null
& adb -s $EmuSerial logcat -c | Out-Null

$sp = New-Object System.IO.Ports.SerialPort($portName, 115200, [System.IO.Ports.Parity]::None, 8, [System.IO.Ports.StopBits]::One)
$sp.DtrEnable = $true
$sp.RtsEnable = $true
$sp.WriteTimeout = 500
$sp.ReadTimeout = 500

$logProc = $null
$txFrames = 0
$txErrors = 0
$chunksById = @{}

try {
    $sp.Open()
    Write-Output "[EMU->$portName->S9] BRIDGE_STARTED emu=$EmuSerial s9=$S9Serial port=$portName"

    $psi = New-Object System.Diagnostics.ProcessStartInfo
    $psi.FileName = "adb"
    $psi.Arguments = "-s $EmuSerial logcat -v raw -s CasperHUD-EMU-L2:D"
    $psi.UseShellExecute = $false
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $false
    $psi.CreateNoWindow = $true

    $logProc = [System.Diagnostics.Process]::Start($psi)
    $reader = $logProc.StandardOutput

    while (-not $logProc.HasExited) {
        $line = $reader.ReadLine()
        if ($null -eq $line) { break }
        if (-not $line.StartsWith("F:")) { continue }

        # Format: F:<id>:<idx>/<total>:<b64chunk>
        $p1 = $line.IndexOf(':', 2)
        if ($p1 -le 2) { continue }
        $p2 = $line.IndexOf(':', $p1 + 1)
        if ($p2 -le $p1) { continue }

        $id = $line.Substring(2, $p1 - 2)
        $partStr = $line.Substring($p1 + 1, $p2 - $p1 - 1)
        $slash = $partStr.IndexOf('/')
        if ($slash -le 0) { continue }

        $idx = 0
        $total = 0
        if (-not [int]::TryParse($partStr.Substring(0, $slash), [ref]$idx)) { continue }
        if (-not [int]::TryParse($partStr.Substring($slash + 1), [ref]$total)) { continue }
        if ($total -le 0 -or $idx -lt 0 -or $idx -ge $total) { continue }

        $b64 = $line.Substring($p2 + 1).Trim()
        if ($total -eq 1) {
            $fullB64 = $b64
        } else {
            if (-not $chunksById.ContainsKey($id)) {
                # Prevent unbounded growth if a log line drops
                if ($chunksById.Count -gt 8) { $chunksById.Clear() }
                $chunksById[$id] = New-Object string[] $total
            }
            $arr = $chunksById[$id]
            if ($arr.Length -ne $total) {
                $chunksById.Remove($id)
                continue
            }
            $arr[$idx] = $b64
            if ($idx -lt ($total - 1)) { continue }
            $complete = $true
            for ($k = 0; $k -lt $total; $k++) {
                if ($null -eq $arr[$k]) { $complete = $false; break }
            }
            $chunksById.Remove($id)
            if (-not $complete) { continue }
            $fullB64 = [string]::Join("", $arr)
        }

        try {
            $bytes = [Convert]::FromBase64String($fullB64)
            $sp.Write($bytes, 0, $bytes.Length)
            $txFrames++
            if (($txFrames % 20) -eq 0 -or $txFrames -le 3) {
                Write-Output "[EMU->$portName->S9] txFrames=$txFrames txErrors=$txErrors lastBytes=$($bytes.Length)"
            }
        } catch {
            $txErrors++
            if (($txErrors % 5) -eq 1) {
                Write-Output "[EMU->$portName->S9] writeErr=$txErrors ($($_.Exception.Message))"
            }
        }
    }
} finally {
    if ($null -ne $logProc -and -not $logProc.HasExited) {
        try { $logProc.Kill() } catch {}
    }
    if ($null -ne $logProc) { $logProc.Dispose() }
    if ($sp.IsOpen) { try { $sp.Close() } catch {} }
    $sp.Dispose()
    try { & adb -s $EmuSerial shell "rm -f $markPath" 2>$null | Out-Null } catch {}
    Write-Output "[EMU->$portName->S9] BRIDGE_STOPPED txFrames=$txFrames txErrors=$txErrors"
}
