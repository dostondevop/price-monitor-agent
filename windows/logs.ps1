# Follows the log file (Ctrl+C to stop). Tokens are masked by the app before writing.
param([int]$Lines = 50)
Get-Content (Join-Path $env:LOCALAPPDATA "PriceMonitor\logs\price-monitor.log") -Tail $Lines -Wait -Encoding UTF8
