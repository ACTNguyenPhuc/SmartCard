<#
.SYNOPSIS
  Tải icon Font Awesome Free (SVG) vào desktop/src/main/resources/icons/fa/.
.EXAMPLE
  .\tools\fa-icon.ps1 user
  .\tools\fa-icon.ps1 user,house,gear
  .\tools\fa-icon.ps1 circle -Style regular      # lưu thành regular-circle.svg
  .\tools\fa-icon.ps1 github -Style brands       # lưu thành brands-github.svg
.NOTES
  Nguồn: https://github.com/FortAwesome/Font-Awesome (6.x) - Icons CC BY 4.0.
  Style khác solid được đặt tên <style>-<tên>.svg; Icons.get("regular-circle", 16).
#>
param(
    [Parameter(Mandatory = $true, Position = 0)][string[]]$Name,
    [Parameter(Position = 1)][ValidateSet('solid', 'regular', 'brands')][string]$Style = 'solid',
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
[Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
$outDir = Join-Path $PSScriptRoot '..\desktop\src\main\resources\icons\fa'
New-Item -ItemType Directory -Force -Path $outDir | Out-Null
$outDir = (Resolve-Path $outDir).Path

$failed = 0
foreach ($n in $Name) {
    $n = $n.Trim().ToLower()
    if ($n -eq '') { continue }
    $fileName = if ($Style -eq 'solid') { "$n.svg" } else { "$Style-$n.svg" }
    $dest = Join-Path $outDir $fileName
    if ((Test-Path $dest) -and -not $Force) { Write-Host "[skip] $fileName đã có"; continue }
    $url = "https://raw.githubusercontent.com/FortAwesome/Font-Awesome/6.x/svgs/$Style/$n.svg"
    try {
        $resp = Invoke-WebRequest -Uri $url -UseBasicParsing
        $svg = $resp.Content
        if ($svg -is [byte[]]) { $svg = [Text.Encoding]::UTF8.GetString($svg) }
        if ($svg -notmatch '<svg') { throw "Nội dung không phải SVG" }
        [IO.File]::WriteAllText($dest, $svg, (New-Object Text.UTF8Encoding($false)))
        Write-Host "[ok]   $fileName"
    } catch {
        $failed++
        $code = $null
        if ($_.Exception.Response) { $code = [int]$_.Exception.Response.StatusCode }
        if ($code -eq 404) { Write-Host "[LỖI]  Không có icon '$n' trong style '$Style' (HTTP 404): $url" -ForegroundColor Red }
        else { Write-Host "[LỖI]  Tải '$n' thất bại: $($_.Exception.Message)" -ForegroundColor Red }
    }
}
if ($failed -gt 0) { exit 1 }
