# Installs Price Monitor for the current user (no Administrator needed).
# Usage (from the project folder, after `mvn package`):  powershell -ExecutionPolicy Bypass -File windows\install.ps1
$ErrorActionPreference = "Stop"

$root = Join-Path $env:LOCALAPPDATA "PriceMonitor"
$app  = Join-Path $root "app"
$jarSrc = Join-Path $PSScriptRoot "..\target\price-monitor.jar"

# 1. Java 17+
$javaw = (Get-Command javaw.exe -ErrorAction SilentlyContinue).Source
if (-not $javaw) {
    Write-Host "Java 17+ not found. Install Temurin 17 JRE: https://adoptium.net/temurin/releases/?version=17&os=windows" -ForegroundColor Red
    exit 1
}
$verLine = (& java -version 2>&1 | Select-Object -First 1).ToString()
if ($verLine -match '"(\d+)') { if ([int]$Matches[1] -lt 17) { Write-Host "Java $($Matches[1]) is too old; need 17+." -ForegroundColor Red; exit 1 } }
Write-Host "Java: $verLine"

if (-not (Test-Path $jarSrc)) { Write-Host "Build first: mvn -DskipTests package  (missing $jarSrc)" -ForegroundColor Red; exit 1 }

# 2. Folders, JAR, config, .env
foreach ($d in "app","data","logs","backups","data\thumbs","data\cards") { New-Item -ItemType Directory -Force (Join-Path $root $d) | Out-Null }
Copy-Item $jarSrc (Join-Path $app "price-monitor.jar") -Force
$yml = Join-Path $root "application.yml"
if (-not (Test-Path $yml)) {
@"
# Local overrides (optional). Environment variables / .env still work.
pm:
  quiet-hours: "off"
  digest-coalesce-minutes: 10
  reference-follow-increases: false
"@ | Out-File -Encoding utf8 $yml
}

$envFile = Join-Path $root ".env"
if (-not (Test-Path $envFile)) {
    $tokenSec = Read-Host "Telegram bot token (from @BotFather)" -AsSecureString
    $token = [Runtime.InteropServices.Marshal]::PtrToStringAuto([Runtime.InteropServices.Marshal]::SecureStringToBSTR($tokenSec))
    $ids = Read-Host "Allowed Telegram user ID(s), comma-separated (ask @userinfobot)"
@"
TELEGRAM_BOT_TOKEN=$token
TELEGRAM_ALLOWED_USER_IDS=$ids
"@ | Out-File -Encoding ascii $envFile
    # user-only ACL
    icacls $envFile /inheritance:r /grant:r "$($env:USERNAME):(R,W)" | Out-Null
    Remove-Variable token
    Write-Host ".env written (readable only by $env:USERNAME)"
}

# 3. Scheduled task: at logon + watchdog every 5 min, never time-limited
$jvm = "-Xms32m -Xmx128m -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:ReservedCodeCacheSize=32m -XX:MaxMetaspaceSize=128m -Djava.awt.headless=true"
$action   = New-ScheduledTaskAction -Execute $javaw -Argument "$jvm -jar `"$app\price-monitor.jar`"" -WorkingDirectory $app
$logon    = New-ScheduledTaskTrigger -AtLogOn -User $env:USERNAME
$logon.Delay = "PT1M"
$watchdog = New-ScheduledTaskTrigger -Once -At (Get-Date) -RepetitionInterval (New-TimeSpan -Minutes 5)
$settings = New-ScheduledTaskSettingsSet -ExecutionTimeLimit ([TimeSpan]::Zero) -MultipleInstances IgnoreNew `
            -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -StartWhenAvailable -DontStopOnIdleEnd `
            -RestartCount 999 -RestartInterval (New-TimeSpan -Minutes 1)
Register-ScheduledTask -TaskName "PriceMonitor" -Action $action -Trigger $logon,$watchdog -Settings $settings -RunLevel Limited -Force | Out-Null

# Make sure the repetition has no end date
$t = Get-ScheduledTask -TaskName "PriceMonitor"
$rep = $t.Triggers[1].Repetition
if ($rep.Duration -and $rep.Duration -ne "") {
    $xml = Export-ScheduledTask -TaskName "PriceMonitor"
    $xml = $xml -replace "<Duration>[^<]*</Duration>", ""
    Register-ScheduledTask -TaskName "PriceMonitor" -Xml $xml -Force | Out-Null
    Write-Host "Removed repetition end date."
}

# 4. Sleep hint (not forced)
Write-Host ""
Write-Host "Tip: to keep the PC awake while plugged in run:  powercfg /change standby-timeout-ac 0" -ForegroundColor Yellow

# 5. Start and wait for "Bot started"
Start-ScheduledTask -TaskName "PriceMonitor"
$log = Join-Path $root "logs\price-monitor.log"
Write-Host "Starting..."
for ($i = 0; $i -lt 60; $i++) {
    Start-Sleep -Seconds 2
    if ((Test-Path $log) -and (Select-String -Path $log -Pattern "Bot started" -Quiet)) { Write-Host "Bot started. Send /start to your bot." -ForegroundColor Green; exit 0 }
}
Write-Host "Not started yet - check $log (or run windows\logs.ps1)" -ForegroundColor Yellow
