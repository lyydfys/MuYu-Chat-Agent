<#
.SYNOPSIS
    SP-MODEL-CATALOG: emit (and only on explicit confirmation, run) Hugging Face mirror uploads.

.DESCRIPTION
    Reads the manifests produced by manifest.ps1 and prints the exact `huggingface-cli` commands that
    would create the mirror repositories and upload the artifacts.

    DEFAULTS ARE SAFE:
      * no `-Apply`  -> dry-run. Nothing is created, nothing is uploaded, no network call is made.
      * `-Apply` without `-ConfirmUpload` -> refused.
      * gated / sensitive manifests are skipped unless `-IncludeGated` is passed, because a public
        repository must never receive uncensored/abliterated weights or non-commercial terms.
      * a manifest whose local file is missing, or whose SHA-256 does not match the manifest, is
        reported as a failure and is **not** uploaded (even with `-Apply`).

    This script never stores a token: `huggingface-cli` reads its own credentials. Do not paste
    tokens into this file or into the command line.

.PARAMETER ManifestDir
    Directory of `<entryId>.json` manifests. Default: <TMP>\model-mirror\manifest

.PARAMETER StagingDir
    Directory holding the downloaded artifacts that will be uploaded.
    Default: <TMP>\model-mirror\staging

.PARAMETER Org
    Target Hugging Face organisation. Default: mca-models

.PARAMETER Only
    Restrict to these entry ids (comma separated or repeated).

.PARAMETER CreateRepos
    Also print/run `huggingface-cli repo create`.

.PARAMETER IncludeGated
    Include gated/sensitive manifests. Still requires `-Apply -ConfirmUpload` to execute.

.PARAMETER Apply
    Execute the printed commands. Requires `-ConfirmUpload`.

.PARAMETER ConfirmUpload
    Second explicit confirmation for `-Apply`.

.PARAMETER Cli
    huggingface-cli executable name/path. Default: huggingface-cli

.EXAMPLE
    .\scripts\model-mirror\upload.ps1
    # dry-run: prints the commands and the verification table only

.EXAMPLE
    .\scripts\model-mirror\upload.ps1 -Apply -ConfirmUpload -Only mca-gemma4_12b_litertlm_gpu
#>
[CmdletBinding()]
param(
    [string] $ManifestDir,
    [string] $StagingDir,
    [string] $Org = 'mca-models',
    [string[]] $Only = @(),
    [switch] $CreateRepos,
    [switch] $IncludeGated,
    [switch] $Apply,
    [switch] $ConfirmUpload,
    [string] $Cli = 'huggingface-cli'
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$tmpRoot = if ($env:TMP -and (Test-Path -LiteralPath $env:TMP)) { $env:TMP } else { Join-Path $repo 'build\tmp' }
if (-not $ManifestDir) { $ManifestDir = Join-Path $tmpRoot 'model-mirror\manifest' }
if (-not $StagingDir) { $StagingDir = Join-Path $tmpRoot 'model-mirror\staging' }
if (-not (Test-Path -LiteralPath $ManifestDir)) {
    throw "missing manifest directory: $ManifestDir (run scripts\model-mirror\manifest.ps1 first)"
}

$Only = @($Only | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

# --- Refuse an unconfirmed write ------------------------------------------------------------------
$dryRun = -not $Apply
if ($Apply -and -not $ConfirmUpload) {
    [Console]::Error.WriteLine('upload.ps1: -Apply requires -ConfirmUpload. Nothing was uploaded.')
    exit 3
}
if ($Apply -and -not (Get-Command $Cli -ErrorAction SilentlyContinue)) {
    [Console]::Error.WriteLine("upload.ps1: '$Cli' not found on PATH; install huggingface_hub or pass -Cli. Nothing was uploaded.")
    exit 3
}

$manifests = @(Get-ChildItem -LiteralPath $ManifestDir -Filter '*.json' |
    Where-Object { $_.Name -ne 'index.json' } |
    Sort-Object Name |
    ForEach-Object { Get-Content -LiteralPath $_.FullName -Raw -Encoding UTF8 | ConvertFrom-Json })
if ($Only.Count -gt 0) {
    $manifests = @($manifests | Where-Object { $Only -contains $_.entryId })
}
if ($manifests.Count -eq 0) {
    Write-Host 'upload.ps1: no manifests selected; nothing to do.'
    exit 0
}

Write-Host ''
Write-Host ('mode        : {0}' -f $(if ($dryRun) { 'DRY-RUN (prints commands only)' } else { 'APPLY (executes commands)' }))
Write-Host ('manifest dir: {0}' -f $ManifestDir)
Write-Host ('staging     : {0}' -f $StagingDir)
Write-Host ('org         : {0}' -f $Org)
Write-Host ''

$planned = 0
$skipped = 0
$failed = 0

foreach ($manifest in $manifests) {
    $entryId = $manifest.entryId
    $mirrorRepo = if ($manifest.mirrorRepo) { [string]$manifest.mirrorRepo } else { "$Org/mca-$entryId" }
    $targetName = ($mirrorRepo -split '/')[-1]
    $targetRepo = "$Org/$targetName"

    if (($manifest.gated -or $manifest.sensitive) -and -not $IncludeGated) {
        Write-Host ("SKIP  {0,-38} gated/sensitive: {1}" -f $entryId, $(if ($manifest.gateReason) { $manifest.gateReason } else { 'sensitive content' })) -ForegroundColor Yellow
        $skipped++
        continue
    }

    if (-not $manifest.license.url) {
        Write-Host ("WARN  {0,-38} license.url is null: fill the publisher terms URL before publishing" -f $entryId) -ForegroundColor Yellow
    }

    # Verify every local artifact against the manifest digest before anything can be uploaded.
    $verificationFailed = $false
    foreach ($file in $manifest.files) {
        $localPath = Join-Path (Join-Path $StagingDir $entryId) ($file.path -replace '/', [System.IO.Path]::DirectorySeparatorChar)
        if (-not (Test-Path -LiteralPath $localPath)) {
            Write-Host ("MISS  {0,-38} {1} (run manifest.ps1 -Download)" -f $entryId, $file.path) -ForegroundColor Yellow
            $verificationFailed = $true
            continue
        }
        $observed = (Get-FileHash -LiteralPath $localPath -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($file.sha256 -and $observed -ne $file.sha256) {
            Write-Host ("BAD   {0,-38} {1} sha256 manifest={2} local={3}" -f $entryId, $file.path, $file.sha256, $observed) -ForegroundColor Red
            $verificationFailed = $true
            continue
        }
        if ($file.sizeBytes -and (Get-Item -LiteralPath $localPath).Length -ne [long]$file.sizeBytes) {
            Write-Host ("BAD   {0,-38} {1} size manifest={2} local={3}" -f $entryId, $file.path, $file.sizeBytes, (Get-Item -LiteralPath $localPath).Length) -ForegroundColor Red
            $verificationFailed = $true
        }
    }

    if ($verificationFailed -and -not $dryRun) {
        Write-Host ("FAIL  {0,-38} local artifacts unverified; refusing to upload" -f $entryId) -ForegroundColor Red
        $failed++
        continue
    }

    $commands = @()
    if ($CreateRepos) {
        $commands += ("{0} repo create {1} --repo-type model" -f $Cli, $targetRepo)
    }
    foreach ($file in $manifest.files) {
        $localPath = Join-Path (Join-Path $StagingDir $entryId) ($file.path -replace '/', [System.IO.Path]::DirectorySeparatorChar)
        $commands += ('{0} upload {1} "{2}" "{3}" --revision main' -f $Cli, $targetRepo, $localPath, $file.path)
    }
    $commands += ('# manifest.json: write {0}/manifest.json into {1} after the immutable revision is known' -f $entryId, $targetRepo)

    if ($verificationFailed) {
        Write-Host ("PLAN  {0,-38} (local artifacts missing/unverified; dry-run only)" -f $entryId) -ForegroundColor Yellow
    } else {
        Write-Host ("PLAN  {0,-38} {1} file(s), {2} bytes" -f $entryId, $manifest.files.Count, (($manifest.files | Measure-Object -Property sizeBytes -Sum).Sum))
    }
    foreach ($command in $commands) {
        Write-Host ('        ' + $command)
    }

    if (-not $dryRun) {
        foreach ($command in $commands) {
            if ($command.StartsWith('#')) { continue }
            Write-Host ('RUN   ' + $command) -ForegroundColor Cyan
            # Split the printed command into argv without shell evaluation.
            $argv = @($command -split ' ')
            $exe = $argv[0]
            $rest = @($argv | Select-Object -Skip 1)
            & $exe @rest
            if ($LASTEXITCODE -ne 0) {
                Write-Host ("FAIL  {0}: '{1}' exited {2}" -f $entryId, $exe, $LASTEXITCODE) -ForegroundColor Red
                $failed++
                break
            }
        }
    }
    $planned++
}

Write-Host ''
Write-Host ("planned : {0}" -f $planned)
Write-Host ("skipped : {0}" -f $skipped)
Write-Host ("failed  : {0}" -f $failed)
if ($dryRun) {
    Write-Host 'dry-run complete: nothing was created or uploaded. Pass -Apply -ConfirmUpload to execute.' -ForegroundColor Green
}
if ($failed -gt 0) { exit 1 }
exit 0
