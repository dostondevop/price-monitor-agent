# Optional: downloads the official Inter release (OFL) from GitHub and copies the 5 weights used by the cards
# into src/main/resources/fonts. Rebuild afterwards.
$ErrorActionPreference = "Stop"
$ver = "4.1"
$zip = Join-Path $env:TEMP "Inter-$ver.zip"
$out = Join-Path $env:TEMP "Inter-$ver"
Invoke-WebRequest "https://github.com/rsms/inter/releases/download/v$ver/Inter-$ver.zip" -OutFile $zip
Expand-Archive $zip -DestinationPath $out -Force
$dest = Join-Path $PSScriptRoot "..\src\main\resources\fonts"
foreach ($w in "Regular","Medium","SemiBold","Bold","ExtraBold") {
    $f = Get-ChildItem $out -Recurse -Filter "Inter-$w.ttf" | Select-Object -First 1
    if (-not $f) { $f = Get-ChildItem $out -Recurse -Filter "Inter-$w.otf" | Select-Object -First 1 }
    if ($f) { Copy-Item $f.FullName $dest -Force; Write-Host "copied $($f.Name)" }
}
Get-ChildItem $dest -Filter "Inter-*.otf" | Where-Object { Test-Path ($_.FullName -replace '\.otf$','.ttf') } | Remove-Item
Write-Host "Done. Rebuild the project."
