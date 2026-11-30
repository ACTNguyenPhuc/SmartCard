# Bien dich + convert 1 applet tu file .java bat ky (phai co dong "package ...;")
# In ra 3 dong cho client doc:  @@CAP=...  @@PKG=<hex>  @@APPLET=<hex>
param([Parameter(Mandatory)][string]$Source)
$ErrorActionPreference = "Stop"

$Root = Split-Path -Parent $PSScriptRoot
$SDK  = Join-Path $Root "SDK"
$JDK  = "C:\Program Files\Java\jdk-21"
$env:JAVA_HOME = $JDK

$Src = Get-Item -LiteralPath $Source
if ($Src.Extension -ne ".java") { throw "Hay chon 1 file .java (dang chon: $($Src.Name))" }
$m = Select-String -LiteralPath $Src.FullName -Pattern '^\s*package\s+([\w.]+)\s*;' | Select-Object -First 1
if (!$m) { throw "File $($Src.Name) chua co dong 'package ...;'. Applet Java Card bat buoc nam trong 1 package." }
$Pkg   = $m.Matches[0].Groups[1].Value
$Class = $Src.BaseName

# AID: bai<N>_... -> 0xN (giu nhu cu); ten khac -> ma bam ra 1 byte
if ($Pkg -match '^bai(\d+)_') { $n = [int]$Matches[1] % 256 }
else { $n = 16; foreach ($ch in $Pkg.ToCharArray()) { $n = ($n * 31 + [int]$ch) % 240 }; $n += 16 }
$hexN      = "{0:X2}" -f $n
$PkgAid    = "0x11:0x22:0x33:0x44:0x55:0x$hexN"
$AppletAid = "$PkgAid`:0x00"

$Work    = Join-Path $Root ("Tools\build\" + $Pkg)
$Classes = Join-Path $Work "classes"
New-Item -ItemType Directory -Force $Classes | Out-Null

Write-Host "[build] $Pkg.$Class" -ForegroundColor Cyan
$api = "$SDK\lib\api_classic-3.2.0.jar;$SDK\lib\api_classic_annotations-3.2.0.jar"
$files = Get-ChildItem $Src.DirectoryName -Filter *.java | ForEach-Object { $_.FullName }
& "$JDK\bin\javac.exe" -g -source 10 -target 10 -Xlint:-options -cp $api -d $Classes $files
if ($LASTEXITCODE) { throw "Loi bien dich" }

& "$SDK\bin\converter.bat" -classdir $Classes -d $Work -out CAP -target 3.2.0 `
    -applet $AppletAid "$Pkg.$Class" $Pkg $PkgAid 1.0
if ($LASTEXITCODE) { throw "Loi convert (class $Class co 'extends Applet' khong?)" }

$Cap = Get-ChildItem $Work -Recurse -Filter *.cap | Select-Object -First 1
Write-Output "@@CAP=$($Cap.FullName)"
Write-Output ("@@PKG=" + ($PkgAid -replace '0x','' -replace ':',''))
Write-Output ("@@APPLET=" + ($AppletAid -replace '0x','' -replace ':',''))
