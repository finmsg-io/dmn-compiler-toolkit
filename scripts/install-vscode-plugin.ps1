<#
.SYNOPSIS
    Builds dmn-lsp, packages the DMN Decision DSL VS Code extension (.vsix), and installs it.

.DESCRIPTION
    Ready-to-use helper script that:
      1. Cleans stale dmn-lsp server JARs.
      2. Builds the shaded dmn-lsp-*-server.jar via Maven.
      3. Bundles the server JAR into editors/vscode/server/.
      4. Compiles the TypeScript extension and packages a .vsix.
      5. Installs the .vsix into VS Code (or a compatible fork via -CodeCmd).

.EXAMPLE
    .\scripts\install-vscode-plugin.ps1
.EXAMPLE
    .\scripts\install-vscode-plugin.ps1 -Offline -CodeCmd cursor
.EXAMPLE
    .\scripts\install-vscode-plugin.ps1 -SkipInstall
#>
[CmdletBinding()]
param(
    [switch]$SkipMavenBuild,
    [switch]$Offline,
    [switch]$SkipInstall,
    [string]$CodeCmd = "code",
    [string]$MavenExe = ""
)

Set-StrictMode -Version Latest
$ErrorActionPreference = "Stop"

$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot "..")).Path
$LspTarget = Join-Path $RepoRoot "dmn-lsp\target"
$ExtDir = Join-Path $RepoRoot "editors\vscode"
$ExtServerDir = Join-Path $ExtDir "server"

function Resolve-MavenExecutable {
    param([string]$Override)
    if ($Override) {
        if (-not (Test-Path $Override)) {
            throw "Specified Maven executable not found: $Override"
        }
        return $Override
    }
    $cmd = Get-Command mvn.cmd, mvn -ErrorAction SilentlyContinue | Select-Object -First 1
    if ($cmd) { return $cmd.Source }
    foreach ($envVar in @($env:MAVEN_HOME, $env:M2_HOME)) {
        if ($envVar) {
            $candidate = Join-Path $envVar "bin\mvn.cmd"
            if (Test-Path $candidate) { return $candidate }
        }
    }
    $localTools = Get-ChildItem "C:\10-tools\apache-maven-*\bin\mvn.cmd" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1
    if ($localTools) { return $localTools.FullName }
    throw "Maven (mvn.cmd) not found. Add Maven to PATH or pass -MavenExe <path\to\mvn.cmd>."
}

Push-Location $RepoRoot
try {
    if (-not $SkipMavenBuild) {
        $mvn = Resolve-MavenExecutable -Override $MavenExe
        Write-Host "==> Cleaning stale dmn-lsp server JARs..." -ForegroundColor Cyan
        Get-ChildItem (Join-Path $LspTarget "dmn-lsp-*-server.jar") -ErrorAction SilentlyContinue | Remove-Item -Force

        $mvnArgs = @("-pl", "dmn-lsp", "-am", "-DskipTests", "package")
        if ($Offline) { $mvnArgs = @("-o") + $mvnArgs }
        Write-Host "==> Building dmn-lsp shaded server JAR ($mvn $($mvnArgs -join ' '))..." -ForegroundColor Cyan
        & $mvn @mvnArgs
        if ($LASTEXITCODE -ne 0) {
            throw "Maven build failed with exit code $LASTEXITCODE."
        }
    }

    $serverJar = Get-ChildItem (Join-Path $LspTarget "dmn-lsp-*-server.jar") -ErrorAction SilentlyContinue |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if (-not $serverJar) {
        throw "No dmn-lsp-*-server.jar found in $LspTarget. Re-run without -SkipMavenBuild."
    }

    Write-Host "==> Bundling $($serverJar.Name) into editors/vscode/server/..." -ForegroundColor Cyan
    New-Item -ItemType Directory -Force $ExtServerDir | Out-Null
    Get-ChildItem (Join-Path $ExtServerDir "dmn-lsp-*.jar") -ErrorAction SilentlyContinue | Remove-Item -Force
    Copy-Item $serverJar.FullName $ExtServerDir -Force

    Push-Location $ExtDir
    try {
        if (-not (Test-Path (Join-Path $ExtDir "node_modules"))) {
            Write-Host "==> Installing VS Code extension dependencies..." -ForegroundColor Cyan
            npm install
            if ($LASTEXITCODE -ne 0) { throw "npm install failed." }
        }

        Write-Host "==> Compiling VS Code extension TypeScript..." -ForegroundColor Cyan
        npm run compile
        if ($LASTEXITCODE -ne 0) { throw "npm run compile failed." }

        Write-Host "==> Packaging .vsix..." -ForegroundColor Cyan
        Get-ChildItem (Join-Path $ExtDir "dmn-decision-dsl-*.vsix") -ErrorAction SilentlyContinue | Remove-Item -Force
        # Node 22.0-22.11 requires --experimental-require-module for @vscode/vsce's ESM parse5 dependency
        $prevNodeOptions = $env:NODE_OPTIONS
        try {
            $nodeVer = (node -v 2>$null)
            if ($nodeVer -match '^v22\.([0-9]|1[01])\.' -and ($prevNodeOptions -notmatch 'experimental-require-module')) {
                $env:NODE_OPTIONS = ("$prevNodeOptions --experimental-require-module").Trim()
            }
            npx --yes @vscode/vsce package
            if ($LASTEXITCODE -ne 0) { throw "vsce package failed." }
        } finally {
            $env:NODE_OPTIONS = $prevNodeOptions
        }

        $vsix = Get-ChildItem (Join-Path $ExtDir "dmn-decision-dsl-*.vsix") |
            Sort-Object LastWriteTime -Descending | Select-Object -First 1
        if (-not $vsix) { throw "Expected .vsix artifact not found in $ExtDir." }

        Write-Host "==> Packaged: $($vsix.FullName)" -ForegroundColor Green

        if (-not $SkipInstall) {
            $codeBin = Get-Command $CodeCmd -ErrorAction SilentlyContinue | Select-Object -First 1
            if (-not $codeBin) {
                Write-Warning "'$CodeCmd' CLI was not found on PATH. Install manually via Extensions -> '...' -> Install from VSIX: $($vsix.FullName)"
            } else {
                Write-Host "==> Installing $($vsix.Name) into '$CodeCmd'..." -ForegroundColor Cyan
                & $codeBin.Source --install-extension $vsix.FullName --force
                if ($LASTEXITCODE -ne 0) { throw "$CodeCmd --install-extension failed." }
                Write-Host "==> Done! Reload VS Code (Ctrl+Shift+P -> Developer: Reload Window) and open a .decision file." -ForegroundColor Green
            }
        }
    } finally {
        Pop-Location
    }
} finally {
    Pop-Location
}
