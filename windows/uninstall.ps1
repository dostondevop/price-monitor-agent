# Removes the scheduled task. Data (%LOCALAPPDATA%\PriceMonitor, including the SQLite database file) is kept unless -Purge.
param([switch]$Purge)
& (Join-Path $PSScriptRoot "stop.ps1")
Unregister-ScheduledTask -TaskName "PriceMonitor" -Confirm:$false -ErrorAction SilentlyContinue
Write-Host "Scheduled task removed."
if ($Purge) {
    Remove-Item -Recurse -Force (Join-Path $env:LOCALAPPDATA "PriceMonitor")
    Write-Host "Data folder removed (database, backups, logs)."
}
