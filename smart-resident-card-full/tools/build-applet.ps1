# Build applet Smart Resident Card: javac -> converter (CAP + EXP + JCA).
# Dung:  powershell -ExecutionPolicy Bypass -File tools\build-applet.ps1 [-Api 3.0.5] [-Target 3.0.5] [-Jdk <path>]
# Ket qua: applet\out\cap\  (smartresident\javacard\smartresident.cap, .exp, .jca)
param(
    [string]$Api    = "3.0.5",        # api_classic-<ver>.jar dung de bien dich
    [string]$Target = "3.0.5",        # -target cua converter
    [string]$Jdk    = $env:JAVA_HOME  # JDK 17..21; mac dinh JAVA_HOME, roi toi C:\Program Files\Java\jdk-21
)
$ErrorActionPreference = "Stop"

$Here   = Split-Path -Parent $MyInvocation.MyCommand.Path
$Full   = Split-Path -Parent $Here                      # smart-resident-card-full
$Applet = Join-Path $Full "applet"
$Sdk    = Resolve-Path (Join-Path $Full "..\SDK")       # D:\KMALearn\JavaSmartCard\SDK
if (-not $Jdk -or -not (Test-Path "$Jdk\bin\javac.exe")) { $Jdk = "C:\Program Files\Java\jdk-21" }
$env:JAVA_HOME = $Jdk

$Pkg       = "smartresident"
$PkgAid    = "0xF0:0x53:0x52:0x43:0x41:0x52:0x44"
$AppletAid = "$PkgAid`:0x01"
$Out       = Join-Path $Applet "out"
$Classes   = Join-Path $Out "classes"
$CapDir    = Join-Path $Out "cap"
Remove-Item -Recurse -Force $Classes, $CapDir -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $Classes, $CapDir | Out-Null

$apiJar = "$Sdk\lib\api_classic-$Api.jar"
if (-not (Test-Path $apiJar)) { throw "Khong thay $apiJar" }

Write-Host "[1/2] javac (api_classic-$Api, --release 8)" -ForegroundColor Cyan
$files = Get-ChildItem (Join-Path $Applet "src") -Recurse -Filter *.java | ForEach-Object { $_.FullName }
& "$Jdk\bin\javac.exe" -encoding UTF-8 --release 8 -g -Xlint:all,-options -cp $apiJar -d $Classes $files
if ($LASTEXITCODE) { throw "Loi bien dich" }

Write-Host "[2/2] converter -> CAP/EXP/JCA (target $Target)" -ForegroundColor Cyan
& "$Sdk\bin\converter.bat" -classdir $Classes -d $CapDir -out CAP EXP JCA -target $Target `
    -applet $AppletAid "$Pkg.SmartResidentApplet" $Pkg $PkgAid 1.0
if ($LASTEXITCODE) { throw "Loi convert (xem huong dan trong applet\README.md)" }

$Cap = Get-ChildItem $CapDir -Recurse -Filter *.cap | Select-Object -First 1
Write-Host "CAP: $($Cap.FullName)" -ForegroundColor Green
Write-Output "@@CAP=$($Cap.FullName)"
Write-Output "@@PKG=F0535243415244"
Write-Output "@@APPLET=F053524341524401"
