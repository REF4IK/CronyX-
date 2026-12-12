#requires -Version 5.1
[CmdletBinding()]
param(
    [string]$SourceRoot = $env:CROSS86_SOURCE_ROOT,
    [string]$ToolchainRoot = $env:CROSS86_LLVM_ROOT,
    [string]$Zstd = $env:CROSS86_ZSTD,
    [int]$Jobs = 2
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

$revision = 'df58927d6a6534efa2ba406379bd2a71d0efd70c'
$version = '0.1.0-df58927d'
if (-not $SourceRoot) { $SourceRoot = 'C:\Temp\opencode\cross86' }
if (-not $ToolchainRoot) { $ToolchainRoot = 'C:\Temp\opencode\llvm-mingw-20261202-ucrt-x86_64' }
if (-not $Zstd) { $Zstd = 'C:\Temp\opencode\zstd-v1.5.7-win64\zstd.exe' }
$SourceRoot = (Resolve-Path -LiteralPath $SourceRoot).Path
$ToolchainRoot = (Resolve-Path -LiteralPath $ToolchainRoot).Path
$binRoot = Join-Path $ToolchainRoot 'bin'
$assetRoot = Join-Path (Split-Path -Parent $PSScriptRoot) 'app\src\main\assets\cross86'

function Invoke-Checked([string]$Executable, [string[]]$Arguments) {
    & $Executable @Arguments | Out-Host
    if ($LASTEXITCODE -ne 0) { throw "$Executable failed (exit $LASTEXITCODE)" }
}

function Set-WineBuiltinMarker([string]$Path) {
    $marker = New-Object byte[] 32
    [Text.Encoding]::ASCII.GetBytes('Wine builtin DLL').CopyTo($marker, 0)
    $stream = [IO.File]::Open($Path, [IO.FileMode]::Open, [IO.FileAccess]::Write)
    try {
        $stream.Position = 64
        $stream.Write($marker, 0, $marker.Length)
    } finally {
        $stream.Dispose()
    }
}

function Test-TranslatorDll([string]$Path, [string[]]$Exports, [switch]$Hybrid) {
    $inspection = (& (Join-Path $binRoot 'llvm-readobj.exe') --file-headers --coff-exports --coff-imports --coff-load-config $Path | Out-String)
    if ($LASTEXITCODE -ne 0) { throw "Cannot inspect $Path" }
    foreach ($export in $Exports) {
        if ($inspection -notmatch ('(?m)^\s+Name: ' + [regex]::Escape($export) + '\s*$')) {
            throw "Missing Wine export $export in $Path"
        }
    }
    if ($Hybrid -and ($inspection -notmatch 'Format: COFF-ARM64X\b' -or $inspection -notmatch 'HybridObject\s*\{')) {
        throw "Missing ARM64X view in $Path"
    }
    if ($inspection -match '(?im)^\s+Name: (?:vcruntime\S*|libgcc\S*|libstdc\+\+\S*|libwinpthread\S*|libc\+\+|libunwind)\.dll\s*$') {
        throw "Unexpected compiler runtime DLL dependency in $Path"
    }
}

Push-Location $SourceRoot
try {
    $actualRevision = (& git rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0 -or $actualRevision -ne $revision) {
        throw "Expected cross86 revision $revision, got $actualRevision"
    }
    if (& git status --porcelain) { throw 'Use an unmodified cross86 checkout for the bundled version.' }
    foreach ($file in @('aarch64-w64-mingw32-clang.exe', 'arm64ec-w64-mingw32-clang.exe', 'arm64ec-w64-mingw32-dlltool.exe', 'llvm-lib.exe', 'llvm-dlltool.exe', 'ld.lld.exe', 'llvm-readobj.exe')) {
        if (-not (Test-Path -LiteralPath (Join-Path $binRoot $file))) { throw "Incomplete LLVM-MinGW: missing $file" }
    }
    if (-not (Test-Path -LiteralPath $Zstd)) { throw "Set -Zstd to zstd.exe: $Zstd" }

    $targets = @('aarch64-pc-windows-msvc', 'arm64ec-pc-windows-msvc', 'aarch64-pc-windows-gnullvm')
    $installed = @(& rustup target list --installed)
    foreach ($target in $targets) {
        if ($target -notin $installed) { throw "Missing Rust target. Run: rustup target add $($targets -join ' ')" }
    }
    $env:Path = "$binRoot;$env:Path"
    $rustHost = (& rustc -vV | Select-String '^host: ').ToString().Substring(6)
    if ($rustHost -eq 'x86_64-pc-windows-gnu') {
        # Rust already ships the GNU host linker and its matching libgcc libraries.
        # These are for build scripts/proc macros; translator DLLs use LLVM-MinGW.
        $sysroot = (& rustc --print sysroot).Trim()
        $env:CARGO_TARGET_X86_64_PC_WINDOWS_GNU_LINKER = Join-Path $sysroot 'lib\rustlib\x86_64-pc-windows-gnu\bin\self-contained\ld.exe'
        $env:CARGO_TARGET_X86_64_PC_WINDOWS_GNU_RUSTFLAGS = '-C link-self-contained=yes -C linker-flavor=ld'
        $env:CC_x86_64_pc_windows_gnu = Join-Path $binRoot 'x86_64-w64-mingw32-clang.exe'
        $env:AR_x86_64_pc_windows_gnu = Join-Path $binRoot 'llvm-ar.exe'
    }

    $nativeClang = Join-Path $binRoot 'aarch64-w64-mingw32-clang.exe'
    $ecClang = Join-Path $binRoot 'arm64ec-w64-mingw32-clang.exe'
    $env:CC_aarch64_pc_windows_msvc = $nativeClang
    $env:AR_aarch64_pc_windows_msvc = Join-Path $binRoot 'llvm-lib.exe'
    $env:ARFLAGS_aarch64_pc_windows_msvc = '/machine:arm64'
    # cc-rs otherwise overrides MinGW with the MSVC target, losing its headers.
    $env:CFLAGS_aarch64_pc_windows_msvc = '--target=aarch64-w64-windows-gnu'
    $env:CC_arm64ec_pc_windows_msvc = $ecClang
    $env:AR_arm64ec_pc_windows_msvc = Join-Path $binRoot 'llvm-lib.exe'
    $env:ARFLAGS_arm64ec_pc_windows_msvc = '/machine:arm64ec'
    $env:CFLAGS_arm64ec_pc_windows_msvc = '--target=arm64ec-w64-windows-gnu'
    $env:CC_aarch64_pc_windows_gnullvm = $nativeClang
    $env:AR_aarch64_pc_windows_gnullvm = Join-Path $binRoot 'llvm-ar.exe'
    $env:CARGO_TARGET_AARCH64_PC_WINDOWS_GNULLVM_LINKER = $nativeClang

    foreach ($frontend in @(
        @{ package = 'frontend-wow64'; target = 'aarch64-pc-windows-msvc' },
        @{ package = 'frontend-arm64ec'; target = 'arm64ec-pc-windows-msvc' }
    )) {
        Invoke-Checked cargo @('build', '--locked', '--package', $frontend.package, '--target', $frontend.target, '--profile', 'release', '--jobs', "$Jobs")
    }
    $env:CARGO_TARGET_AARCH64_PC_WINDOWS_GNULLVM_RUSTFLAGS = '-C target-feature=+crt-static'
    Invoke-Checked cargo @('build', '--locked', '--package', 'code-cache', '--bin', 'cross86-cache-service', '--target', 'aarch64-pc-windows-gnullvm', '--profile', 'release', '--jobs', "$Jobs")

    $wowOut = Join-Path $SourceRoot 'target\aarch64-pc-windows-msvc\release'
    $ecOut = Join-Path $SourceRoot 'target\arm64ec-pc-windows-msvc\release'
    $wowSource = Join-Path $SourceRoot 'frontends\frontend-wow64'
    $ecSource = Join-Path $SourceRoot 'frontends\frontend-arm64ec'
    $linker = Join-Path $binRoot 'ld.lld.exe'
    $builtins = (& $nativeClang --print-libgcc-file-name).Trim()
    $ecBuiltins = (& $ecClang --print-libgcc-file-name).Trim()
    $ntdll = (& $ecClang '-print-file-name=libntdll.a').Trim()
    $kernel32 = (& $ecClang '-print-file-name=libkernel32.a').Trim()

    Invoke-Checked $nativeClang @('-c', '-O2', "$wowSource\entry.S", '-o', "$wowOut\wow64-entry.o")
    Invoke-Checked (Join-Path $binRoot 'llvm-dlltool.exe') @('-m', 'arm64', '-d', "$wowSource\wow64.def", '-l', "$wowOut\libwow64.a")
    Invoke-Checked $linker @('-flavor', 'link', '/machine:arm64', '/dll', '/noentry', '/nodefaultlib', '/timestamp:0', "/def:$wowSource\exports.def", "/out:$wowOut\cross86-wow64.dll", "$wowOut\wow64-entry.o", "$wowOut\frontend_wow64.lib", "$wowOut\libwow64.a", "$ToolchainRoot\aarch64-w64-mingw32\lib\libntdll.a", $builtins)

    Invoke-Checked (Join-Path $binRoot 'arm64ec-w64-mingw32-dlltool.exe') @('-d', "$ecSource\ntdll-cross86.def", '-k', '-l', "$ecOut\libntdll-cross86.a")
    foreach ($assembly in @('entry', 'exports-arm64ec', 'load-config')) {
        Invoke-Checked $ecClang @('-c', '-O2', "$ecSource\$assembly.S", '-o', "$ecOut\$assembly.o")
    }
    Invoke-Checked $nativeClang @('-c', '-O2', "$ecSource\native-load-config.S", '-o', "$ecOut\native-load-config.o")
    Invoke-Checked $linker @('-flavor', 'link', '/machine:arm64x', '/dll', '/noentry', '/nodefaultlib', '/timestamp:0', "/out:$ecOut\cross86-arm64ec.dll", "$ecOut\native-load-config.o", "$ecOut\entry.o", "$ecOut\exports-arm64ec.o", "$ecOut\load-config.o", "$ecOut\frontend_arm64ec.lib", "$ecOut\libntdll-cross86.a", $ntdll, $kernel32, $ecBuiltins)

    Set-WineBuiltinMarker "$wowOut\cross86-wow64.dll"
    Set-WineBuiltinMarker "$ecOut\cross86-arm64ec.dll"
    Test-TranslatorDll "$wowOut\cross86-wow64.dll" @('BTCpuProcessInit', 'BTCpuSimulate', 'BTCpuThreadInit')
    Test-TranslatorDll "$ecOut\cross86-arm64ec.dll" @('ProcessInit', 'BeginSimulation', 'DispatchJump', 'ExitToX64') -Hybrid

    $stage = Join-Path $SourceRoot 'target\cronyx-package'
    New-Item -ItemType Directory -Path $stage, $assetRoot -Force | Out-Null
    Copy-Item -LiteralPath "$wowOut\cross86-wow64.dll", "$ecOut\cross86-arm64ec.dll", "$SourceRoot\target\aarch64-pc-windows-gnullvm\release\cross86-cache-service.exe" -Destination $stage -Force
    $archive = Join-Path $assetRoot "cross86-$version.tzst"
    Invoke-Checked tar.exe @('-cf', "$stage\cross86.tar", '-C', $stage, 'cross86-arm64ec.dll', 'cross86-wow64.dll', 'cross86-cache-service.exe')
    Invoke-Checked $Zstd @('-q', '-f', '-19', '--threads=1', "$stage\cross86.tar", '-o', $archive)
    Invoke-Checked $Zstd @('-q', '--test', $archive)
    Write-Host "[cross86] Packaged $version ($revision): $archive"
    Get-FileHash -LiteralPath $archive -Algorithm SHA256
} finally {
    Pop-Location
}
