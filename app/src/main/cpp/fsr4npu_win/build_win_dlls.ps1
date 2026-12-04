param(
    [string]$Compiler = "x86_64-w64-mingw32-gcc",
    [string]$OutputDirectory
)

$ErrorActionPreference = "Stop"
$srcDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$cc = (Get-Command $Compiler -CommandType Application -ErrorAction Stop).Source
$machine = & $cc -dumpmachine
if ($LASTEXITCODE -ne 0 -or $machine -notmatch '^x86_64.*(mingw|windows.*gnu)') {
    throw "Expected a MinGW-w64 x86_64 compiler, got: $machine"
}
if ($OutputDirectory) {
    $outDir = $ExecutionContext.SessionState.Path.GetUnresolvedProviderPathFromPSPath($OutputDirectory)
} else {
    $outDir = Join-Path (Resolve-Path (Join-Path $srcDir "..\..\assets")).Path "fsr4_bridge"
}
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$cflags = @("-O2", "-shared", "-Wall", "-Wextra", "-Wno-unused-function", "-static-libgcc", "-I$srcDir", "-I$srcDir\..\fsr4npu")

function Invoke-BridgeBuild {
    param([string]$Source, [string]$Definition, [string]$OutputPath, [switch]$Math)
    $buildArgs = @($cflags) + @((Join-Path $srcDir $Source), (Join-Path $srcDir $Definition))
    if ($Math) { $buildArgs += "-lm" }
    $buildArgs += @("-o", $OutputPath)
    & $cc @buildArgs
    if ($LASTEXITCODE -ne 0) { throw "Bridge compilation failed: $Source (exit $LASTEXITCODE)" }
    if (-not (Test-Path -LiteralPath $OutputPath) -or (Get-Item -LiteralPath $OutputPath).Length -eq 0) {
        throw "Compiler did not produce a DLL: $OutputPath"
    }
}

Write-Host "Building FidelityFX API 2.0 (FSR 4.1.1) Vulkan + DX12 bridge DLL..."
$ffxOut = Join-Path $outDir "amd_fidelityfx_vk.dll"
Invoke-BridgeBuild wl_ffx_bridge.c wl_ffx_bridge.def $ffxOut -Math
foreach ($alias in @("amd_fidelityfx_dx12.dll", "amd_fidelityfx_upscaler_vk.dll", "amd_fidelityfx_upscaler_dx12.dll", "amd_fidelityfx_loader_dx12.dll")) {
    Copy-Item -Force $ffxOut (Join-Path $outDir $alias)
}

Write-Host "Building Intel XeSS (libxess.dll) DX12 + Vulkan -> FSR 4 NPU bridge..."
$xessOut = Join-Path $outDir "libxess.dll"
Invoke-BridgeBuild wl_xess_bridge.c libxess.def $xessOut -Math

Write-Host "Building AMD FSR 3 (ffx_fsr3upscaler_x64.dll) DX12 + Vulkan -> FSR 4 NPU bridge..."
$fsr3Out = Join-Path $outDir "ffx_fsr3upscaler_x64.dll"
Invoke-BridgeBuild wl_fsr23_bridge.c ffx_fsr3upscaler_x64.def $fsr3Out -Math

Write-Host "Building AMD FSR 2 (ffx_fsr2_api_x64.dll) DX12 + Vulkan -> FSR 4 NPU bridge..."
$fsr2Out = Join-Path $outDir "ffx_fsr2_api_x64.dll"
Invoke-BridgeBuild wl_fsr23_bridge.c ffx_fsr2_api_x64.def $fsr2Out -Math

Write-Host "Building OptiScaler-style nvngx.dll (Vulkan + DX12 DLSS -> FSR 4 NPU)..."
$ngxOut = Join-Path $outDir "nvngx.dll"
Invoke-BridgeBuild wl_ngx_bridge.c nvngx.def $ngxOut -Math
foreach ($alias in @("_nvngx.dll", "nvngx_dlss.dll")) {
    Copy-Item -Force $ngxOut (Join-Path $outDir $alias)
}

Write-Host "Building nvapi64.dll RTX/DLSS unlock shim..."
$nvapiOut = Join-Path $outDir "nvapi64.dll"
Invoke-BridgeBuild wl_nvapi_shim.c nvapi64.def $nvapiOut

Get-ChildItem $outDir | Select-Object Name, Length
