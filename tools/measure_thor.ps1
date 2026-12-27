$ErrorActionPreference = 'Stop'
# Read-only Thor sampling. Pass a serial and optional sample count as positional arguments.
# USB input includes the screen and conversion losses. Only compare like scenes and charging states.
if (!$args.Count) { throw 'Usage: pwsh -File tools/measure_thor.ps1 SERIAL [samples]' }
$serial = [string]$args[0]
$count = if ($args.Count -gt 1) { [int]$args[1] } else { 40 }
if ($count -lt 1) { throw 'At least one sample is required.' }
$adb = Join-Path $env:LOCALAPPDATA 'Android/Sdk/platform-tools/adb.exe'
if (!(Test-Path $adb)) { $adb = (Get-Command adb.exe).Source }
function Read-ThorShell {
    $lines = & $adb -s $serial shell @args
    if ($LASTEXITCODE) { throw "ADB read failed for $serial" }
    $lines
}
if ((Read-ThorShell getprop ro.product.model).Trim() -ne 'AYN Thor') { throw 'Expected AYN Thor' }
$log = '/sdcard/Games/GearsOfWar3/gow3/logs/stdout.txt'
$folder = Join-Path $PSScriptRoot '../out'
New-Item -ItemType Directory -Force -Path $folder | Out-Null
$prefix = Join-Path $folder ('thor-' + (Get-Date -Format yyyyMMdd-HHmmss))
$rows = foreach ($i in 1..$count) {
    $data = Read-ThorShell cat /sys/class/power_supply/usb/uevent /sys/class/power_supply/battery/current_now /sys/class/kgsl/kgsl-3d0/gpuclk /sys/class/kgsl/kgsl-3d0/gpubusy /sys/class/power_supply/battery/temp
    $usb = @{}
    foreach ($line in $data) {
        if ($line -match '^POWER_SUPPLY_(ONLINE|VOLTAGE_NOW|CURRENT_NOW)=(-?\d+)$') { $usb[$Matches[1]] = [double]$Matches[2] }
    }
    $busy = $data[-2].Trim() -split '\s+'
    [pscustomobject]@{
        time = Get-Date -Format 'yyyy-MM-dd HH:mm:ss.fff'
        usbW = if ($usb.ONLINE -eq 1 -and $usb.CURRENT_NOW -gt 0 -and $usb.VOLTAGE_NOW -gt 0) {
            [math]::Round($usb.CURRENT_NOW * $usb.VOLTAGE_NOW / 1e12, 3)
        }
        batteryUa = [double]$data[-4]
        gpuMHz = [double]$data[-3] / 1e6
        busyPct = if ([double]$busy[1] -gt 0) { [math]::Round(100 * [double]$busy[0] / [double]$busy[1], 2) }
        tempC = [double]$data[-1] / 10
    }
    if ($i -lt $count) { Start-Sleep -Milliseconds 925 }
}
$rows | Export-Csv "$prefix-power.csv" -Encoding UTF8
Read-ThorShell tail -n (100 + 10 * $count) $log |
    Where-Object { $_ -match 'EN (frames 5 s|gpu time 5 s|work 5 s|occlusion boxes|device 60 s|null draws 5 s)' } |
    Set-Content "$prefix-engine.log" -Encoding UTF8
$rows | Where-Object { $null -ne $_.usbW } | Measure-Object -Property usbW,gpuMHz,busyPct,batteryUa -Average -Minimum -Maximum |
    Format-Table Property,Count,Average,Minimum,Maximum
Write-Output "PC sample times and device log times must be aligned before comparison. Files at $prefix-*"
