# Sinh file .launch cho Eclipse: moi file applet (.java co "extends Applet") trong BaiThucHanh*
# ra 1 file "Run <Class> (<package>).launch" trong EclipseLab\LabClient. Chay lai script moi khi them applet moi.
$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$Out  = Join-Path $Root "EclipseLab\LabClient"
$Fwd  = { param($p) $p.Replace('\','/') }
$props  = & $Fwd (Join-Path $Root "SDK\samples\client.config.properties")
$script = & $Fwd (Join-Path $Root "Tools\build-applet.ps1")

# xoa cac file do script nay tao truoc do
Get-ChildItem $Out -Filter "Run *.launch" -ErrorAction SilentlyContinue | Remove-Item

$n = 0
foreach ($dir in Get-ChildItem $Root -Directory -Filter "BaiThucHanh*") {
    foreach ($f in Get-ChildItem $dir.FullName -Recurse -Filter *.java) {
        $text = Get-Content -LiteralPath $f.FullName -Raw -Encoding UTF8
        if ($text -notmatch '(?m)^\s*public\s+class\s+\w+\s+extends\s+Applet\b') { continue }
        $pm = [regex]::Match($text, '(?m)^\s*package\s+([\w.]+)\s*;')
        if (!$pm.Success) { continue }
        $pkg = $pm.Groups[1].Value
        $src = & $Fwd $f.FullName
        $args = "&quot;$src&quot;&#13;&#10;$props&#13;&#10;$script"
        $xml = @"
<?xml version="1.0" encoding="UTF-8" standalone="no"?>
<launchConfiguration type="org.eclipse.jdt.launching.localJavaApplication">
    <booleanAttribute key="org.eclipse.jdt.launching.ATTR_USE_START_ON_FIRST_THREAD" value="true"/>
    <stringAttribute key="org.eclipse.jdt.launching.MAIN_TYPE" value="apdushell.ApduShell"/>
    <stringAttribute key="org.eclipse.jdt.launching.MODULE_NAME" value="apdushell"/>
    <stringAttribute key="org.eclipse.jdt.launching.PROGRAM_ARGUMENTS" value="$args"/>
    <stringAttribute key="org.eclipse.jdt.launching.PROJECT_ATTR" value="LabClient"/>
    <stringAttribute key="org.eclipse.jdt.launching.VM_ARGUMENTS" value="--add-modules ALL-MODULE-PATH"/>
</launchConfiguration>
"@
        $name = "Run $($f.BaseName) ($pkg).launch"
        [IO.File]::WriteAllText((Join-Path $Out $name), $xml, (New-Object Text.UTF8Encoding($false)))
        Write-Host "  + $name"
        $n++
    }
}
Write-Host "Da tao $n file launch trong $Out. Trong Eclipse: chuot phai LabClient -> Refresh." -ForegroundColor Green
