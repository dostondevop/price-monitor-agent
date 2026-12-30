# Stop, back up the current JAR, copy the newly built JAR, start.
$ErrorActionPreference = "Stop"
$app = Join-Path $env:LOCALAPPDATA "PriceMonitor\app"
$new = Join-Path $PSScriptRoot "..\target\price-monitor.jar"
if (-not (Test-Path $new)) { Write-Host "Build first: mvn -DskipTests package" -ForegroundColor Red; exit 1 }
& (Join-Path $PSScriptRoot "stop.ps1")
Start-Sleep -Seconds 2
$jar = Join-Path $app "price-monitor.jar"
if (Test-Path $jar) { Copy-Item $jar (Join-Path $app ("price-monitor.{0}.jar.bak" -f (Get-Date -Format yyyyMMdd-HHmm))) }
Copy-Item $new $jar -Force
Get-ChildItem $app -Filter "*.jar.bak" | Sort-Object LastWriteTime -Descending | Select-Object -Skip 3 | Remove-Item
Start-ScheduledTask -TaskName "PriceMonitor"
Write-Host "Updated and started." -ForegroundColor Green
