# Stops the scheduled task and the javaw process running price-monitor.jar.
Stop-ScheduledTask -TaskName "PriceMonitor" -ErrorAction SilentlyContinue
Get-CimInstance Win32_Process -Filter "Name = 'javaw.exe'" |
    Where-Object { $_.CommandLine -like "*price-monitor.jar*" } |
    ForEach-Object { Stop-Process -Id $_.ProcessId -Force; Write-Host "Stopped PID $($_.ProcessId)" }
