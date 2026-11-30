# Cach dung:  .\Tools\lab.ps1 -Bai 1      (Bai = 1..5)
#             .\Tools\lab.ps1 -Bai 1 -BuildOnly   (chi build ra file .cap, dung cho Eclipse)
# Bien dich -> convert ra CAP -> bat simulator -> nap applet -> go APDU tu ban phim
param([Parameter(Mandatory)][ValidateRange(1,5)][int]$Bai, [switch]$BuildOnly)
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$SDK  = Join-Path $Root "SDK"
$JDK  = "C:\Program Files\Java\jdk-21"          # JDK 17..21 deu duoc
$env:JAVA_HOME = $JDK
$Port = 9025

$Dir   = Get-ChildItem (Join-Path $Root "BaiThucHanh1") -Directory -Filter "bai${Bai}_*" | Select-Object -First 1
$Java  = Get-ChildItem $Dir.FullName -Filter *.java | Select-Object -First 1
$Pkg   = $Dir.Name
$Class = $Java.BaseName
$PkgAid    = "0x11:0x22:0x33:0x44:0x55:0x0$Bai"
$AppletAid = "$PkgAid`:0x00"
$Work  = Join-Path $Root "Tools\build\bai$Bai"
$Classes = Join-Path $Work "classes"
New-Item -ItemType Directory -Force $Classes | Out-Null

Write-Host "[1/4] Bien dich $Pkg/$Class ..." -ForegroundColor Cyan
$api = "$SDK\lib\api_classic-3.2.0.jar;$SDK\lib\api_classic_annotations-3.2.0.jar"
& "$JDK\bin\javac.exe" -g -source 10 -target 10 -Xlint:-options -cp $api -d $Classes $Java.FullName
if ($LASTEXITCODE) { throw "Bien dich loi" }

Write-Host "[2/4] Convert sang CAP ..." -ForegroundColor Cyan
& "$SDK\bin\converter.bat" -classdir $Classes -d $Work -out CAP -target 3.2.0 `
    -applet $AppletAid "$Pkg.$Class" $Pkg $PkgAid 1.0
if ($LASTEXITCODE) { throw "Convert loi" }
$Cap = Get-ChildItem $Work -Recurse -Filter *.cap | Select-Object -First 1
if ($BuildOnly) { Write-Host "CAP: $($Cap.FullName)" -ForegroundColor Green; return }

# Client (bien dich 1 lan)
$Mods = Join-Path $Root "Tools\build\client"
$MP = "$SDK\client\AMService\amservice.jar;$SDK\client\COMService\socketprovider.jar"
if (!(Test-Path "$Mods\apdushell\module-info.class")) {
    New-Item -ItemType Directory -Force "$Mods\apdushell" | Out-Null
    & "$JDK\bin\javac.exe" -p $MP -d "$Mods\apdushell" "$PSScriptRoot\client\module-info.java" "$PSScriptRoot\client\apdushell\ApduShell.java"
    if ($LASTEXITCODE) { throw "Bien dich client loi" }
}

Write-Host "[3/4] Simulator ..." -ForegroundColor Cyan
$sim = $null
if (!(Test-NetConnection localhost -Port $Port -InformationLevel Quiet -WarningAction SilentlyContinue)) {
    $sim = Start-Process "$SDK\runtime\bin\jcsw.exe" -ArgumentList "-p=$Port" -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 2
}

try {
    Write-Host "[4/4] Nap applet va mo cua so nhap APDU" -ForegroundColor Cyan
    $aid = ($AppletAid -replace "0x","" -replace ":","")
    $pid_ = ($PkgAid   -replace "0x","" -replace ":","")
    & "$JDK\bin\java.exe" -p "$MP;$Mods" --add-modules ALL-MODULE-PATH -m apdushell/apdushell.ApduShell `
        $Cap.FullName "$SDK\samples\client.config.properties" $pid_ $aid
}
finally {
    if ($sim) { Stop-Process -Id $sim.Id -Force }
}
