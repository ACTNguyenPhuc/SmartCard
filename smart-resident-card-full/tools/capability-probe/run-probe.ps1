$ErrorActionPreference = "Stop"
$Sdk = (Resolve-Path (Join-Path (Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)) "..\..\SDK")).Path
$Jdk = "C:\Program Files\Java\jdk-21"
$env:JAVA_HOME = $Jdk
$Here = Split-Path -Parent $MyInvocation.MyCommand.Path
$Classes = "$Here\out\classes"; $CapDir = "$Here\out\cap"; $Mods = "$Here\out\mods"
Remove-Item -Recurse -Force "$Here\out" -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force $Classes, $CapDir, "$Mods\probeclient" | Out-Null
& "$Jdk\bin\javac.exe" -encoding UTF-8 --release 8 -g -cp "$Sdk\lib\api_classic-3.2.0.jar" -d $Classes "$Here\src\probe\CapProbe.java"
if ($LASTEXITCODE) { throw "javac applet" }
& "$Sdk\bin\converter.bat" -classdir $Classes -d $CapDir -out CAP EXP JCA -target 3.2.0 -applet 0xF0:0x50:0x52:0x4F:0x42:0x45:0x01 probe.CapProbe probe 0xF0:0x50:0x52:0x4F:0x42:0x45 1.0
if ($LASTEXITCODE) { throw "converter" }
$Cap = (Get-ChildItem $CapDir -Recurse -Filter *.cap | Select-Object -First 1).FullName
$MP = "$Sdk\client\AMService\amservice.jar;$Sdk\client\COMService\socketprovider.jar"
& "$Jdk\bin\javac.exe" -encoding UTF-8 -p $MP -d "$Mods\probeclient" "$Here\client\module-info.java" "$Here\client\probeclient\Probe.java"
if ($LASTEXITCODE) { throw "javac client" }
$Port = 9029
$sim = Start-Process "$Sdk\runtime\bin\jcsw.exe" -ArgumentList "-p=$Port" -PassThru -WindowStyle Hidden
Start-Sleep -Seconds 2
try {
  & "$Jdk\bin\java.exe" "-Donly=$($env:PROBE_ONLY)" "-DpssTests=$($env:PSS_TESTS)" "-DpssFull=$($env:PSS_FULL)" -p "$MP;$Mods" --add-modules ALL-MODULE-PATH --add-modules jdk.crypto.ec -m probeclient/probeclient.Probe $Cap "$Sdk\samples\client.config.properties" F050524F4245 F050524F424501 "localhost:$Port"
} finally { Stop-Process -Id $sim.Id -Force }
