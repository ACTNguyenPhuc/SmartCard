
$ErrorActionPreference = "Stop"

# Thu muc dich
$Root = "D:\KMALearn\JavaSmartCard"
$SDK = Join-Path $Root "SDK"
$Plugin = Join-Path $Root "Eclipse-Plugin"

# Thu muc nguon
$SimulatorSource = "C:\Users\Admin\Downloads\java_card_devkit_simulator-win-bin-v26.0-b_788-05-MAY-2026"

$ToolsSource = "C:\Users\Admin\Downloads\java_card_devkit_tools-bin-v26.0-b_705-04-MAY-2026"

$PluginSource = "C:\Users\Admin\Downloads\java_card_devkit_eclipse_plugin-bin-v26.0-b_746-05-MAY-2026 (1)"

# Ham kiem tra va sao chep
function Copy-Package($Source, $Destination, $Name) {
    if (!(Test-Path -LiteralPath $Source -PathType Container)) {
        throw "Khong tim thay thu muc: $Source"
    }

    New-Item -ItemType Directory -Path $Destination -Force | Out-Null

    Write-Host "Dang sao chep $Name ..." -ForegroundColor Cyan

    Get-ChildItem -LiteralPath $Source -Force |
        Copy-Item -Destination $Destination -Recurse -Force

    Write-Host "Hoan tat: $Name" -ForegroundColor Green
}

try {
    Write-Host "=== JAVA CARD SETUP ===" -ForegroundColor Yellow

    # Tao thu muc goc
    New-Item -ItemType Directory -Path $Root -Force | Out-Null

    # Gop Tools va Simulator vao cung SDK root
    Copy-Package $SimulatorSource $SDK "Simulator"
    Copy-Package $ToolsSource $SDK "Development Kit Tools"

    # Plugin de rieng
    Copy-Package $PluginSource $Plugin "Eclipse Plugin"

    Write-Host ""
    Write-Host "=== SETUP HOAN TAT ===" -ForegroundColor Green
    Write-Host "SDK: $SDK"
    Write-Host "Plugin: $Plugin"

    Write-Host ""
    Write-Host "Hay kiem tra cac file trong thu muc SDK."
}
catch {
    Write-Host "LOI: $_" -ForegroundColor Red
}

Read-Host "Nhan Enter de dong"
