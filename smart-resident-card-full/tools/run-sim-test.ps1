# Build applet, bat Java Card Simulator (jcsw.exe), nap CAP va chay bo kiem thu APDU (sim-test\apdutest\ApduTest.java).
# Dung:  powershell -ExecutionPolicy Bypass -File tools\run-sim-test.ps1 [-Api 3.0.5 -Target 3.0.5]   (hoac 3.2.0 / 3.2.0)
param([int]$Port = 9027, [string]$Jdk = "C:\Program Files\Java\jdk-21", [string]$Api = "3.0.5", [string]$Target = "3.0.5")
$ErrorActionPreference = "Stop"
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Full = Split-Path -Parent $Here
$Sdk  = (Resolve-Path (Join-Path $Full "..\SDK")).Path
$env:JAVA_HOME = $Jdk

$o = & powershell.exe -NoProfile -ExecutionPolicy Bypass -File (Join-Path $Here "build-applet.ps1") -Jdk $Jdk -Api $Api -Target $Target
if ($LASTEXITCODE) { throw "Build that bai" }
$o | ForEach-Object { Write-Host $_ }
$Cap = ($o | Where-Object { $_ -like "@@CAP=*" } | Select-Object -First 1).Substring(6)
$Pkg = ($o | Where-Object { $_ -like "@@PKG=*" } | Select-Object -First 1).Substring(6)
$App = ($o | Where-Object { $_ -like "@@APPLET=*" } | Select-Object -First 1).Substring(9)

$Mods = Join-Path $Full "applet\out\simtest"
$MP = "$Sdk\client\AMService\amservice.jar;$Sdk\client\COMService\socketprovider.jar"
Remove-Item -Recurse -Force $Mods -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force "$Mods\apdutest" | Out-Null
& "$Jdk\bin\javac.exe" -encoding UTF-8 -p $MP -d "$Mods\apdutest" "$Here\sim-test\module-info.java" "$Here\sim-test\apdutest\ApduTest.java"
if ($LASTEXITCODE) { throw "Bien dich client test loi" }

$sim = $null
if (!(Test-NetConnection localhost -Port $Port -InformationLevel Quiet -WarningAction SilentlyContinue)) {
    $sim = Start-Process "$Sdk\runtime\bin\jcsw.exe" -ArgumentList "-p=$Port" -PassThru -WindowStyle Hidden
    Start-Sleep -Seconds 2
}
try {
    & "$Jdk\bin\java.exe" -p "$MP;$Mods" --add-modules ALL-MODULE-PATH --add-modules jdk.crypto.ec -m apdutest/apdutest.ApduTest `
        $Cap "$Sdk\samples\client.config.properties" $Pkg $App "localhost:$Port"
    $code = $LASTEXITCODE
}
finally { if ($sim) { Stop-Process -Id $sim.Id -Force } }
exit $code
