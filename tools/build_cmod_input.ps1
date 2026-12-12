#requires -Version 5.1
[CmdletBinding()]
param(
    [string]$ToolchainRoot = $env:CMOD_INPUT_LLVM_ROOT,
    [string]$CacheDirectory = $env:CMOD_INPUT_TOOLCHAIN_CACHE,
    [switch]$PrepareToolchainOnly,
    [switch]$Force
)

$ErrorActionPreference = 'Stop'
Set-StrictMode -Version Latest

# This package includes the Windows headers, import libraries and both ARM64 ABIs.
# Do not substitute the Android NDK clang or an x64-only GCC installation.
$distribution = 'llvm-mingw-20261202-ucrt-x86_64'
$archiveSha256 = '89853ceeae5863c9e69b13576d0da910b586aff5b250a3a4c2951cd71b497158'
$archiveUrl = "https://github.com/mstorsjo/llvm-mingw/releases/download/20261202/$distribution.zip"
$projectRoot = Split-Path -Parent $PSScriptRoot
$sourceRoot = Join-Path $projectRoot 'app\src\main\cpp\crony-input'
$assetRoot = Join-Path $projectRoot 'app\src\main\assets\cmod-input'
$manifestPath = Join-Path $assetRoot 'manifest.json'
if ([string]::IsNullOrWhiteSpace($CacheDirectory)) {
    $localData = $env:LOCALAPPDATA
    if ([string]::IsNullOrWhiteSpace($localData)) {
        $localData = [Environment]::GetFolderPath([Environment+SpecialFolder]::LocalApplicationData)
    }
    if ([string]::IsNullOrWhiteSpace($localData)) {
        throw 'Set CMOD_INPUT_TOOLCHAIN_CACHE or -CacheDirectory to a persistent absolute directory.'
    }
    $CacheDirectory = Join-Path $localData 'CronyX\toolchains'
}
$CacheDirectory = [IO.Path]::GetFullPath($CacheDirectory)

function Get-Sha256([string]$Path) {
    return (Get-FileHash -LiteralPath $Path -Algorithm SHA256).Hash.ToLowerInvariant()
}

function Get-TextSha256([string]$Text) {
    $algorithm = [Security.Cryptography.SHA256]::Create()
    try {
        return [BitConverter]::ToString($algorithm.ComputeHash([Text.Encoding]::UTF8.GetBytes($Text))).Replace('-', '').ToLowerInvariant()
    } finally {
        $algorithm.Dispose()
    }
}

function Get-PeInputFiles {
    # snapshot.c is an Android JNI implementation, never a PE source or input.
    $peSources = @('bridge.c', 'xinput.c', 'dinput.c', 'dinput_effects.c')
    return @(Get-ChildItem -LiteralPath $sourceRoot -File | Where-Object {
        $_.Name -in $peSources -or $_.Extension -in @('.h', '.def')
    } | Sort-Object FullName)
}

function Get-RequiredCompilerFiles {
    return @('bin/clang.exe', 'bin/clang-23.exe', 'bin/ld.lld.exe', 'bin/llvm-objcopy.exe', 'bin/llvm-readobj.exe',
        'bin/libclang-cpp.dll', 'bin/libLLVM-23.dll', 'bin/i686-w64-mingw32-clang.exe',
        'bin/x86_64-w64-mingw32-clang.exe', 'bin/aarch64-w64-mingw32-clang.exe')
}

function Test-ToolchainDirectory([string]$Root) {
    foreach ($file in (Get-RequiredCompilerFiles)) {
        if (-not (Test-Path -LiteralPath (Join-Path $Root $file) -PathType Leaf)) { return $false }
    }
    return $true
}

function Get-Toolchain {
    if (-not [string]::IsNullOrWhiteSpace($ToolchainRoot)) {
        return [IO.Path]::GetFullPath($ToolchainRoot)
    }
    $destination = Join-Path $CacheDirectory $distribution
    if (Test-ToolchainDirectory $destination) {
        Write-Host "[cmod-input] Using cached ${distribution}: $destination"
        return $destination
    }

    $archive = Join-Path $CacheDirectory "$distribution.zip"
    # Older builds and the Cross86 setup kept the same pinned archive in Temp.
    # Import it once into the persistent cache instead of downloading it again.
    if (-not (Test-Path -LiteralPath $archive -PathType Leaf)) {
        foreach ($legacyRoot in @('C:\Temp\opencode\tools', 'C:\Temp\opencode')) {
            $legacyArchive = Join-Path $legacyRoot "$distribution.zip"
            if ((Test-Path -LiteralPath $legacyArchive -PathType Leaf) -and
                (Get-Sha256 $legacyArchive) -eq $archiveSha256) {
                Write-Host "[cmod-input] Reusing downloaded archive: $legacyArchive"
                $import = "$archive.$([Guid]::NewGuid().ToString('N')).partial"
                [IO.File]::Copy($legacyArchive, $import)
                Move-Item -LiteralPath $import -Destination $archive
                break
            }
        }
    }
    if (-not (Test-Path -LiteralPath $archive -PathType Leaf)) {
        $download = "$archive.$([Guid]::NewGuid().ToString('N')).partial"
        Write-Host "[cmod-input] Downloading pinned $distribution..."
        $previousProgress = $ProgressPreference
        try {
            $ProgressPreference = 'SilentlyContinue'
            [Net.ServicePointManager]::SecurityProtocol = [Net.ServicePointManager]::SecurityProtocol -bor [Net.SecurityProtocolType]::Tls12
            Invoke-WebRequest -UseBasicParsing -Uri $archiveUrl -OutFile $download
            if ((Get-Sha256 $download) -ne $archiveSha256) {
                throw "Downloaded toolchain failed SHA256 verification: $download"
            }
            Move-Item -LiteralPath $download -Destination $archive
        } finally {
            $ProgressPreference = $previousProgress
        }
    }
    if ((Get-Sha256 $archive) -ne $archiveSha256) {
        throw "Cached toolchain failed SHA256 verification: $archive"
    }

    # Extract to a unique directory so an interrupted extraction cannot look ready.
    $extraction = Join-Path $CacheDirectory "$distribution.extract-$([Guid]::NewGuid().ToString('N'))"
    Write-Host "[cmod-input] Extracting $distribution..."
    New-Item -ItemType Directory -Path $extraction | Out-Null
    $tar = Get-Command tar.exe -CommandType Application -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($tar) {
        # Windows bsdtar extracts this large ZIP much faster than Expand-Archive.
        & $tar.Source -xf $archive -C $extraction
        if ($LASTEXITCODE -ne 0) { throw "Toolchain extraction failed: $archive (exit $LASTEXITCODE)" }
    } else {
        $previousProgress = $ProgressPreference
        try {
            $ProgressPreference = 'SilentlyContinue'
            Expand-Archive -LiteralPath $archive -DestinationPath $extraction
        } finally {
            $ProgressPreference = $previousProgress
        }
    }
    $extractedRoot = Join-Path $extraction $distribution
    if (-not (Test-ToolchainDirectory $extractedRoot)) {
        throw "Toolchain extraction is incomplete: $extraction"
    }
    if (Test-Path -LiteralPath $destination) {
        # Retain incomplete old installs for inspection; only publish complete ones.
        Move-Item -LiteralPath $destination -Destination "$destination.incomplete-$([Guid]::NewGuid().ToString('N'))"
    }
    Move-Item -LiteralPath $extractedRoot -Destination $destination
    Remove-Item -LiteralPath $extraction # Only the now-empty directory is removed.
    return $destination
}

function Publish-File([string]$Source, [string]$Destination) {
    $parent = Split-Path -Parent $Destination
    New-Item -ItemType Directory -Path $parent -Force | Out-Null
    $temporary = "$Destination.$([Guid]::NewGuid().ToString('N')).tmp"
    try {
        [IO.File]::Copy($Source, $temporary)
        if ([IO.File]::Exists($Destination)) {
            # Windows PowerShell coerces ordinary $null to an empty string for
            # this .NET string parameter, which is not a valid backup path.
            [IO.File]::Replace($temporary, $Destination, [System.Management.Automation.Language.NullString]::Value)
        } else {
            [IO.File]::Move($temporary, $Destination)
        }
    } finally {
        if ([IO.File]::Exists($temporary)) { [IO.File]::Delete($temporary) }
    }
}

function Test-CachedAssets([string]$ExpectedBuildHash, [string[]]$ExpectedPaths) {
    if ($Force -or -not (Test-Path -LiteralPath $manifestPath -PathType Leaf) -or
        -not (Test-Path -LiteralPath $statePath -PathType Leaf)) {
        return $false
    }
    try {
        $state = Get-Content -LiteralPath $statePath -Raw | ConvertFrom-Json
        $previous = Get-Content -LiteralPath $manifestPath -Raw | ConvertFrom-Json
        if ($previous.version -ne 1 -or $state.schemaVersion -ne 1 -or $state.buildHash -ne $ExpectedBuildHash -or
            (Get-Sha256 $manifestPath) -ne $state.manifestSha256) {
            return $false
        }
        $artifacts = @($previous.files)
        if ($artifacts.Count -ne $ExpectedPaths.Count) { return $false }
        foreach ($relative in $ExpectedPaths) {
            $records = @($artifacts | Where-Object { $_.path -ceq $relative })
            if ($records.Count -ne 1) { return $false }
            $file = Join-Path $assetRoot $relative
            if (-not (Test-Path -LiteralPath $file -PathType Leaf)) { return $false }
            if ((Get-Sha256 $file) -ne $records[0].sha256) {
                return $false
            }
        }
        return $true
    } catch {
        # A missing, old or interrupted manifest causes a rebuild, never a skip.
        return $false
    }
}

function Test-PeDll([string]$Path, [string]$Architecture, [string]$Definition, [string]$Readobj) {
    $bytes = [IO.File]::ReadAllBytes($Path)
    if ($bytes.Length -lt 256 -or $bytes[0] -ne 0x4D -or $bytes[1] -ne 0x5A) {
        throw "Compiler did not produce a PE DLL: $Path"
    }
    $pe = [BitConverter]::ToInt32($bytes, 0x3C)
    if ($pe -lt 64 -or $pe + 26 -gt $bytes.Length -or [BitConverter]::ToUInt32($bytes, $pe) -ne 0x4550) {
        throw "Invalid PE signature: $Path"
    }
    $expectedMachine = @{ x86 = 0x14C; x64 = 0x8664; arm64x = 0xAA64 }[$Architecture]
    $expectedMagic = if ($Architecture -eq 'x86') { 0x10B } else { 0x20B }
    if ([BitConverter]::ToUInt16($bytes, $pe + 4) -ne $expectedMachine -or
        [BitConverter]::ToUInt16($bytes, $pe + 24) -ne $expectedMagic -or
        ([BitConverter]::ToUInt16($bytes, $pe + 22) -band 0x2000) -eq 0) {
        throw "Wrong PE architecture or missing DLL flag ($Architecture): $Path"
    }
    if ([BitConverter]::ToUInt32($bytes, $pe + 8) -ne 0) {
        throw "Non-reproducible PE timestamp: $Path"
    }

    $inspection = (& $Readobj --file-headers --coff-exports --coff-imports --coff-load-config $Path | Out-String)
    if ($LASTEXITCODE -ne 0) { throw "llvm-readobj failed: $Path" }
    Test-PeExports $inspection $Architecture $Definition $Path
    if ($inspection -match '(?im)^\s+Name: (?:libgcc[^\r\n]*|libstdc\+\+[^\r\n]*|libc\+\+|libunwind|libwinpthread[^\r\n]*)\.dll\s*$') {
        throw "Unexpected compiler runtime DLL dependency: $Path"
    }
}

function Test-PeExports([string]$Inspection, [string]$Architecture, [string]$Definition, [string]$Path) {
    $expectedExports = @()
    $inExports = $false
    foreach ($line in (Get-Content -LiteralPath $Definition)) {
        $clean = ($line -split ';', 2)[0].Trim()
        if ($clean -match '^EXPORTS\b') { $inExports = $true; continue }
        if ($inExports -and $clean -match '^([A-Za-z_?][A-Za-z0-9_?@$]*)') {
            $name = $Matches[1]
            $ordinal = if ($clean -match '(?:^|\s)@(\d+)(?:\s|$)') { [int]$Matches[1] } else { $null }
            $noname = $clean -match '(?:^|\s)NONAME(?:\s|$)'
            if ($noname -and $null -eq $ordinal) { throw "NONAME export requires an ordinal: $Definition" }
            $expectedExports += [pscustomobject]@{ name = $name; ordinal = $ordinal; noname = $noname }
        }
    }
    if ($expectedExports.Count -eq 0) { throw "DEF contains no exports: $Definition" }
    if ($Architecture -eq 'arm64x' -and
        ($Inspection -notmatch 'Format: COFF-ARM64X\b' -or
         $Inspection -notmatch 'HybridObject\s*\{' -or
         $Inspection -notmatch 'Format: COFF-ARM64EC\b' -or
         $Inspection -notmatch 'Arm64X\s*\[')) {
        throw "DLL does not contain both native ARM64 and ARM64EC views: $Path"
    }
    # Check names and ordinals independently in both ARM64X views. In particular,
    # undocumented XInput ordinal-only exports must remain valid NONAME exports.
    $views = @($Inspection -split '(?m)^HybridObject\s*\{', 2)
    foreach ($view in $views) {
        $actualExports = @()
        foreach ($block in [regex]::Matches($view, '(?ms)^\s*Export \{(.*?)^\s*\}')) {
            $exportText = $block.Groups[1].Value
            $nameMatch = [regex]::Match($exportText, '(?m)^\s*Name:([^\r\n]*)')
            $ordinalMatch = [regex]::Match($exportText, '(?m)^\s*Ordinal:\s*(\d+)')
            $rvaMatch = [regex]::Match($exportText, '(?m)^\s*RVA:\s*(0x[0-9A-Fa-f]+|\d+)')
            if ($ordinalMatch.Success -and $rvaMatch.Success) {
                $actualExports += [pscustomobject]@{ name = $nameMatch.Groups[1].Value.Trim(); ordinal = [int]$ordinalMatch.Groups[1].Value; rva = [uint64]$rvaMatch.Groups[1].Value }
            }
        }
        foreach ($expected in $expectedExports) {
            $matching = @($actualExports | Where-Object {
                ($_.rva -ne 0) -and (($null -eq $expected.ordinal) -or ($_.ordinal -eq $expected.ordinal)) -and
                (($expected.noname -and $_.name -eq '') -or (-not $expected.noname -and $_.name -ceq $expected.name))
            })
            if ($matching.Count -ne 1) { throw "Missing or mismatched export '$($expected.name)' (ordinal $($expected.ordinal)) in a PE view: $Path" }
        }
        if ($Architecture -eq 'x86' -and @($actualExports | Where-Object { $_.name -match '@\d+$' }).Count -ne 0) {
            throw "Unexpected stdcall-decorated public exports: $Path"
        }
    }
}

$buildLock = $null
$workDirectory = $null
try {
    New-Item -ItemType Directory -Path $CacheDirectory -Force | Out-Null
    $statePath = Join-Path $CacheDirectory ('cmod-input-state-' + (Get-TextSha256 $projectRoot.ToLowerInvariant()) + '.json')
    try {
        $buildLock = [IO.File]::Open((Join-Path $CacheDirectory 'cmod-input-build.lock'), [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
    } catch {
        throw 'Another cmod-input build is using the toolchain cache. Retry after that build finishes.'
    }
    $llvmRoot = Get-Toolchain
    $binRoot = Join-Path $llvmRoot 'bin'
    $architectures = @(
        [pscustomobject]@{ name = 'x86'; triple = 'i686'; flags = @('-Wl,--kill-at') },
        [pscustomobject]@{ name = 'x64'; triple = 'x86_64'; flags = @() },
        [pscustomobject]@{ name = 'arm64x'; triple = 'aarch64'; flags = @('-marm64x') }
    )
    $compilerFiles = @(Get-RequiredCompilerFiles)
    foreach ($file in $compilerFiles) {
        if (-not (Test-Path -LiteralPath (Join-Path $llvmRoot $file) -PathType Leaf)) {
            throw "Incomplete LLVM-MinGW 20261202 toolchain: missing $file in $llvmRoot"
        }
    }
    $compilerVersion = (& (Join-Path $binRoot 'clang.exe') --version | Out-String).Trim().Split("`n")[0].Trim()
    if ($LASTEXITCODE -ne 0 -or $compilerVersion -notmatch '^clang version 23\.1\.7\b') {
        throw "Expected pinned LLVM-MinGW clang 23.1.7, got: $compilerVersion"
    }
    if ($PrepareToolchainOnly) {
        Write-Host "[cmod-input] Toolchain ready: $llvmRoot ($compilerVersion)"
        exit 0
    }

    # Six DLL identities have separate DEF files, including their own ordinals.
    $xinputNames = @('xinput1_1', 'xinput1_2', 'xinput1_3', 'xinput1_4', 'xinput9_1_0', 'xinputuap')
    $dinputNames = @('dinput8', 'dinput')
    $requiredSources = @('bridge.c', 'bridge.h', 'xinput.c', 'dinput.c') + @($xinputNames + $dinputNames | ForEach-Object { "$_.def" })
    $missingSources = @($requiredSources | Where-Object { -not (Test-Path -LiteralPath (Join-Path $sourceRoot $_) -PathType Leaf) })
    if ($missingSources.Count -gt 0) {
        throw "crony-input sources are incomplete: $($missingSources -join ', '). Expected directory: $sourceRoot"
    }
    $sourceFiles = @(Get-PeInputFiles)
    $sources = @($sourceFiles | ForEach-Object {
        [ordered]@{ path = 'app/src/main/cpp/crony-input/' + $_.FullName.Substring($sourceRoot.Length + 1).Replace('\', '/'); sha256 = Get-Sha256 $_.FullName }
    })
    $sourceHash = Get-TextSha256 (($sources | ForEach-Object { "$($_.path)=$($_.sha256)" }) -join "`n")
    $compilerFiles += @(Get-ChildItem -LiteralPath $binRoot -File -Filter '*.cfg' | ForEach-Object { 'bin/' + $_.Name })
    $compilerFiles += @('bin/libc++.dll', 'bin/libunwind.dll', 'bin/libwinpthread-1.dll')
    $compilerInventory = @($compilerFiles | Sort-Object -Unique | ForEach-Object {
        [ordered]@{ path = $_; sha256 = Get-Sha256 (Join-Path $llvmRoot $_) }
    })
    $compilerHash = Get-TextSha256 (($compilerInventory | ForEach-Object { "$($_.path)=$($_.sha256)" }) -join "`n")
    $recipeHash = Get-Sha256 $PSCommandPath
    $buildHash = Get-TextSha256 ("schema=1`ndistribution=$distribution`narchive=$archiveSha256`nsource=$sourceHash`ncompiler=$compilerHash`nrecipe=$recipeHash")
    $expectedPaths = @($architectures | ForEach-Object {
        $archName = $_.name
        $xinputNames + $dinputNames | ForEach-Object { "$archName/$_.dll" }
    })
    if (Test-CachedAssets $buildHash $expectedPaths) {
        Write-Host '[cmod-input] Sources, compiler and 24 DLL hashes unchanged; skipping PE build.'
        exit 0
    }

    $workDirectory = Join-Path $CacheDirectory "cmod-input-build-$([Guid]::NewGuid().ToString('N'))"
    New-Item -ItemType Directory -Path $workDirectory | Out-Null
    $commonFlags = @('-std=c11', '-O2', '-g0', '-shared', '-Wall', '-Wextra', '-Werror=date-time', '-fno-ident', '-fno-strict-aliasing',
        "-ffile-prefix-map=$projectRoot=.", "-fmacro-prefix-map=$projectRoot=.", "-I$sourceRoot", '-Wl,--no-insert-timestamp', '-Wl,--exclude-all-symbols')
    $readobj = Join-Path $binRoot 'llvm-readobj.exe'
    $artifacts = @()
    foreach ($arch in $architectures) {
        $compiler = Join-Path $binRoot "$($arch.triple)-w64-mingw32-clang.exe"
        $archDirectory = Join-Path $workDirectory $arch.name
        New-Item -ItemType Directory -Path $archDirectory | Out-Null
        foreach ($name in ($xinputNames + $dinputNames)) {
            $isDinput = $name -in $dinputNames
            $definition = Join-Path $sourceRoot "$name.def"
            $source = if ($isDinput) { 'dinput.c' } else { 'xinput.c' }
            $output = Join-Path $archDirectory "$name.dll"
            $buildArguments = $commonFlags + $arch.flags + @((Join-Path $sourceRoot 'bridge.c'), (Join-Path $sourceRoot $source))
            if ($isDinput) { $buildArguments += '-DCMOD_BRIDGE_SOURCE=2' }
            $effects = Join-Path $sourceRoot 'dinput_effects.c'
            if ($isDinput -and (Test-Path -LiteralPath $effects -PathType Leaf)) { $buildArguments += $effects }
            $buildArguments += @($definition, '-lws2_32')
            if ($isDinput) { $buildArguments += @('-lole32', '-ldxguid', '-luuid') }
            # LLD's automatic image base can depend on the random staging path.
            $imageBase = if ($arch.name -eq 'x86') { [int64]0x62000000 } else { [int64]0x180000000 }
            $imageBase += [int64]0x01000000 * [Array]::IndexOf(($xinputNames + $dinputNames), $name)
            $buildArguments += ('-Wl,--image-base,0x{0:x}' -f $imageBase)
            $buildArguments += @('-o', $output)
            Write-Host "[cmod-input] Building $($arch.name)/$name.dll..."
            & $compiler @buildArguments
            if ($LASTEXITCODE -ne 0) { throw "PE build failed: $($arch.name)/$name.dll (exit $LASTEXITCODE)" }
            Test-PeDll $output $arch.name $definition $readobj
            $artifacts += [ordered]@{ path = "$($arch.name)/$name.dll"; architecture = $arch.name; size = (Get-Item -LiteralPath $output).Length; sha256 = Get-Sha256 $output }
        }
    }

    $finalSourceFiles = @(Get-PeInputFiles)
    $finalSourceHash = Get-TextSha256 (($finalSourceFiles | ForEach-Object {
        'app/src/main/cpp/crony-input/' + $_.FullName.Substring($sourceRoot.Length + 1).Replace('\', '/') + '=' + (Get-Sha256 $_.FullName)
    }) -join "`n")
    if ($finalSourceHash -ne $sourceHash) { throw 'cmod-input sources changed during compilation; rerun the build after the edits finish.' }

    $manifest = [ordered]@{
        version = 1
        files = @($artifacts | ForEach-Object { [ordered]@{ path = $_.path; sha256 = $_.sha256 } })
    }
    $stagedManifest = Join-Path $workDirectory 'manifest.json'
    $utf8 = New-Object Text.UTF8Encoding($false)
    [IO.File]::WriteAllText($stagedManifest, (($manifest | ConvertTo-Json -Depth 8) -replace "`r`n", "`n") + "`n", $utf8)
    # Build provenance belongs in the tool cache, outside the installer manifest.
    $state = [ordered]@{
        schemaVersion = 1
        buildHash = $buildHash
        sourceHash = $sourceHash
        compilerHash = $compilerHash
        recipeHash = $recipeHash
        manifestSha256 = Get-Sha256 $stagedManifest
        toolchain = [ordered]@{ distribution = $distribution; archiveSha256 = $archiveSha256; version = $compilerVersion; files = $compilerInventory }
        sources = $sources
    }
    $stagedState = Join-Path $workDirectory 'build-state.json'
    [IO.File]::WriteAllText($stagedState, (($state | ConvertTo-Json -Depth 8) -replace "`r`n", "`n") + "`n", $utf8)
    # Publish only after all three architectures pass. The manifest commits last.
    foreach ($artifact in $artifacts) {
        Publish-File (Join-Path $workDirectory $artifact.path) (Join-Path $assetRoot $artifact.path)
    }
    Publish-File $stagedManifest $manifestPath
    Publish-File $stagedState $statePath
    Write-Host "[cmod-input] Published 24 verified DLLs and SHA256 manifest: $assetRoot"
} catch {
    [Console]::Error.WriteLine("[cmod-input] ERROR: $($_.Exception.Message)")
    if ($workDirectory) { [Console]::Error.WriteLine("[cmod-input] Build work retained at: $workDirectory") }
    exit 1
} finally {
    if ($buildLock) { $buildLock.Dispose() }
}
