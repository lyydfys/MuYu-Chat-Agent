<#
.SYNOPSIS
    SP-MODEL-CATALOG: generate mirror manifests from upstream metadata (read-only, no upload).

.DESCRIPTION
    Reads the plan produced by plan.ps1 (plan.csv + plan-files.csv), resolves each file's exact size
    and SHA-256 from the provider's own listing API, cross-checks them against the catalog pins, and
    writes one `<entryId>.json` manifest plus an `index.json` per run.

    SHA-256 provenance (never guessed):
      * Hugging Face LFS `lfs.oid` is a SHA-256 -> `hf:lfs-oid`
      * ModelScope `repo/files` `Sha256` field   -> `modelscope:Sha256`
      * anything else (e.g. a 40-hex Git blob oid) is treated as MISSING, and the entry is skipped
        unless -AllowMissingSha is given, because a wrong digest would make the mirror unverifiable.

    `-Download` additionally fetches the artifacts into a staging directory and recomputes their
    SHA-256 with Get-FileHash (`downloaded:Get-FileHash`). It is off by default: this script never
    touches a remote repository.

.PARAMETER PlanCsv
    plan.csv from plan.ps1. Default: build\tmp\model-mirror\plan.csv

.PARAMETER FilesCsv
    plan-files.csv from plan.ps1. Default: build\tmp\model-mirror\plan-files.csv

.PARAMETER EntryId
    Only build manifests for these entry ids.

.PARAMETER OutDir
    Manifest output directory. Default: build\tmp\model-mirror\manifest

.PARAMETER StagingDir
    Where -Download writes artifacts. Default: build\tmp\model-mirror\staging

.PARAMETER Download
    Actually download the artifacts and re-hash them. Off by default.

.PARAMETER AllowMissingSha
    Write the manifest even when a file's SHA-256 could not be resolved (marked `sha256: null`).

.EXAMPLE
    .\scripts\model-mirror\manifest.ps1 -EntryId qwen_image_21_q4_k_m

.EXAMPLE
    .\scripts\model-mirror\manifest.ps1 -Download -EntryId gemma4_12b_litertlm_gpu
#>
[CmdletBinding()]
param(
    [string] $PlanCsv,
    [string] $FilesCsv,
    [string[]] $EntryId = @(),
    [string] $OutDir,
    [string] $StagingDir,
    [switch] $Download,
    [switch] $AllowMissingSha
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$tmpRoot = if ($env:TMP -and (Test-Path -LiteralPath $env:TMP)) { $env:TMP } else { Join-Path $repo 'build\tmp' }
if (-not $PlanCsv) { $PlanCsv = Join-Path $tmpRoot 'model-mirror\plan.csv' }
if (-not $FilesCsv) { $FilesCsv = Join-Path $tmpRoot 'model-mirror\plan-files.csv' }
if (-not $OutDir) { $OutDir = Join-Path $tmpRoot 'model-mirror\manifest' }
if (-not $StagingDir) { $StagingDir = Join-Path $tmpRoot 'model-mirror\staging' }

foreach ($required in @($PlanCsv, $FilesCsv)) {
    if (-not (Test-Path -LiteralPath $required)) {
        throw "missing plan input: $required (run scripts\model-mirror\plan.ps1 first)"
    }
}
# -File invocation passes -EntryId a,b,c as one string; normalise it to a real list.
$EntryId = @($EntryId | ForEach-Object { $_ -split ',' } | ForEach-Object { $_.Trim() } | Where-Object { $_ })

New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# ------------------------------------------------------------------------------------------------
# Provider listing APIs. Both return the publisher's own size + SHA-256 for LFS-stored files.
# ------------------------------------------------------------------------------------------------
function Resolve-HuggingFaceFile {
    param([string] $RepoId, [string] $Revision, [string] $Path)
    $encodedRevision = [uri]::EscapeDataString($Revision)
    # huggingface.co is not reachable from every build host; try the mirror front door first
    # and only fall back to the canonical host. This mirrors the resolver policy the app uses.
    # curl is used instead of Invoke-RestMethod: the mirror answers with a 308 redirect and
    # Windows PowerShell 5.1 does not follow 308, so Invoke-RestMethod fails on a reachable URL.
    $endpoints = @('https://hf-mirror.com', 'https://huggingface.co')
    $tree = $null
    $lastError = $null
    foreach ($endpoint in $endpoints) {
        $api = "$endpoint/api/models/$RepoId/tree/${encodedRevision}?recursive=true"
        $tmp = Join-Path $env:TEMP ("mca-tree-" + [guid]::NewGuid().ToString('N') + ".json")
        & curl.exe -s -L --noproxy '*' -m 60 -o $tmp $api 2>$null
        $ok = (Test-Path $tmp) -and ((Get-Item $tmp).Length -gt 0)
        $text = if ($ok) { [System.IO.File]::ReadAllText($tmp) } else { '' }
        Remove-Item $tmp -Force -ErrorAction SilentlyContinue
                        if ($text) {
            $parsed = $text | ConvertFrom-Json -ErrorAction SilentlyContinue
            if ($parsed) { $tree = @($parsed); break }
        }
        $lastError = "empty response from $endpoint"
    }
    if ($null -eq $tree) { throw "hugging face tree unavailable: $lastError" }
    $basename = ($Path -split '/')[-1]
    $match = $tree | Where-Object { $_.type -eq 'file' -and $_.path -eq $Path } | Select-Object -First 1
    if (-not $match) {
        $match = $tree | Where-Object { $_.type -eq 'file' -and $_.path -like "*/$basename" } | Select-Object -First 1
    }
    if (-not $match) { return $null }
    $sha = $null
    $size = [long]$match.size
    if ($match.lfs) {
        $size = [long]$match.lfs.size
        foreach ($candidate in @($match.lfs.oid, $match.lfs.sha256)) {
            if ($candidate -and ([string]$candidate).Trim() -match '^[0-9a-fA-F]{64}$') {
                $sha = ([string]$candidate).Trim().ToLowerInvariant()
                break
            }
        }
    }
    return [pscustomobject]@{
        sizeBytes    = $size
        sha256       = $sha
        sha256Origin = if ($sha) { 'hf:lfs-oid' } else { 'missing:git-oid-only' }
        resolvedPath = [string]$match.path
    }
}

function Resolve-ModelScopeFile {
    param([string] $RepoId, [string] $Revision, [string] $Path)
    $encodedRevision = [uri]::EscapeDataString($Revision)
    $api = "https://www.modelscope.cn/api/v1/models/$RepoId/repo/files?Recursive=true&Revision=${encodedRevision}"
    $response = Invoke-RestMethod -Uri $api -Method Get -TimeoutSec 90 -ErrorAction Stop
    $files = @($response.Data.Files)
    $basename = ($Path -split '/')[-1]
    $match = $files | Where-Object { $_.Type -eq 'blob' -and $_.Path -eq $Path } | Select-Object -First 1
    if (-not $match) {
        $match = $files | Where-Object { $_.Type -eq 'blob' -and $_.Name -eq $basename } | Select-Object -First 1
    }
    if (-not $match) { return $null }
    $sha = $null
    if ($match.Sha256 -and ([string]$match.Sha256).Trim() -match '^[0-9a-fA-F]{64}$') {
        $sha = ([string]$match.Sha256).Trim().ToLowerInvariant()
    }
    return [pscustomobject]@{
        sizeBytes    = [long]$match.Size
        sha256       = $sha
        sha256Origin = if ($sha) { 'modelscope:Sha256' } else { 'missing' }
        resolvedPath = [string]$match.Path
    }
}

function Resolve-RemoteFile {
    param([string] $Provider, [string] $RepoId, [string] $Revision, [string] $Path)
    try {
        if ($Provider -eq 'HUGGING_FACE') {
            return Resolve-HuggingFaceFile -RepoId $RepoId -Revision $Revision -Path $Path
        }
        return Resolve-ModelScopeFile -RepoId $RepoId -Revision $Revision -Path $Path
    } catch {
        Write-Warning ("resolve failed for {0} @ {1}: {2}" -f $Path, $RepoId, $_.Exception.Message)
        return $null
    }
}

function Get-DownloadUrl {
    param([string] $Provider, [string] $RepoId, [string] $Revision, [string] $Path)
    $encodedRevision = [uri]::EscapeDataString($Revision)
    $encodedPath = (($Path -split '/') | ForEach-Object { [uri]::EscapeDataString($_) }) -join '/'
    if ($Provider -eq 'HUGGING_FACE') {
        return "https://huggingface.co/$RepoId/resolve/$encodedRevision/$encodedPath"
    }
    return "https://www.modelscope.cn/models/$RepoId/resolve/$encodedRevision/$encodedPath"
}

# ------------------------------------------------------------------------------------------------
# Build manifests.
# ------------------------------------------------------------------------------------------------
$planRows = @(Import-Csv -LiteralPath $PlanCsv)
$fileRows = @(Import-Csv -LiteralPath $FilesCsv)
$planById = @{}
foreach ($row in $planRows) { $planById[$row.id] = $row }

$targetIds = if ($EntryId.Count -gt 0) {
    $EntryId
} else {
    @($planRows | Where-Object { -not $_.skipReason } | ForEach-Object { $_.id })
}

$manifests = New-Object System.Collections.Generic.List[object]
$skipped = New-Object System.Collections.Generic.List[object]

foreach ($id in $targetIds) {
    $planRow = $planById[$id]
    if (-not $planRow) {
        $skipped.Add([pscustomobject]@{ id = $id; reason = 'not-in-plan' })
        continue
    }
    if ($planRow.skipReason) {
        $skipped.Add([pscustomobject]@{ id = $id; reason = ("plan skip: " + $planRow.skipReason) })
        continue
    }

    $files = @($fileRows | Where-Object { $_.entryId -eq $id })
    if ($files.Count -eq 0) {
        $skipped.Add([pscustomobject]@{ id = $id; reason = 'no-file-rows: catalog exposes no explicit artifact list' })
        continue
    }

    $manifestFiles = New-Object System.Collections.Generic.List[object]
    $failure = $null
    foreach ($file in $files) {
        $remote = Resolve-RemoteFile -Provider $file.provider -RepoId $file.repoId -Revision $file.revision -Path $file.path
        if (-not $remote) {
            $failure = ("unresolved-upstream-file: {0} @ {1}" -f $file.path, $file.repoId)
            break
        }

        $sha = $remote.sha256
        $size = $remote.sizeBytes
        $pinSize = if ($file.sizeBytes) { [long]$file.sizeBytes } else { 0L }
        $pinSha = if ($file.sha256) { ([string]$file.sha256).Trim().ToLowerInvariant() } else { '' }

        if ($pinSize -gt 0L -and $size -gt 0L -and $size -ne $pinSize) {
            $failure = ("size-pin-mismatch: {0} catalog={1} upstream={2}" -f $file.path, $pinSize, $size)
            break
        }
        if ($pinSha -and $sha -and $pinSha -ne $sha) {
            $failure = ("sha256-pin-mismatch: {0} catalog={1} upstream={2}" -f $file.path, $pinSha, $sha)
            break
        }
        if (-not $sha) {
            $sha = if ($pinSha) { $pinSha } else { $null }
        }

        if ($Download) {
            $localPath = Join-Path (Join-Path $StagingDir $id) $file.path
            $localDir = Split-Path -Parent $localPath
            New-Item -ItemType Directory -Force -Path $localDir | Out-Null
            if (-not (Test-Path -LiteralPath $localPath) -or (Get-Item -LiteralPath $localPath).Length -ne $size) {
                Write-Host ("downloading {0} ({1} bytes) -> {2}" -f $file.path, $size, $localPath)
                Invoke-WebRequest -Uri (Get-DownloadUrl -Provider $file.provider -RepoId $file.repoId -Revision $file.revision -Path $file.path) `
                    -OutFile $localPath -TimeoutSec 3600 -UseBasicParsing
            }
            $observed = (Get-FileHash -LiteralPath $localPath -Algorithm SHA256).Hash.ToLowerInvariant()
            if ($sha -and $sha -ne $observed) {
                $failure = ("sha256-download-mismatch: {0} declared={1} observed={2}" -f $file.path, $sha, $observed)
                break
            }
            $sha = $observed
            $remote.sha256Origin = 'downloaded:Get-FileHash'
        }

        if (-not $sha) {
            if (-not $AllowMissingSha) {
                $failure = ("sha256-unresolved: {0} (publisher exposes no LFS/Sha256 digest; pass -AllowMissingSha to record it as null)" -f $file.path)
                break
            }
        }

        $manifestFiles.Add([pscustomobject]@{
                role         = if ($fileRows.Count -eq 1 -or $file.path -eq $planRow.primaryPath) { 'PRIMARY' } else { 'COMPONENT' }
                path         = $file.path
                sizeBytes    = $size
                sha256       = $sha
                sha256Origin = $remote.sha256Origin
                source       = [pscustomobject]@{
                    provider  = $file.provider
                    repo      = $file.repoId
                    revision  = $file.revision
                    path      = $remote.resolvedPath
                    sizeBytes = $size
                    sha256    = $sha
                }
            })
    }

    if ($failure) {
        $skipped.Add([pscustomobject]@{ id = $id; reason = $failure })
        continue
    }

    $licenseId = $planRow.license
    $licenseFiles = @(switch ($licenseId) {
        'apache-2.0' { @('LICENSE') }
        'mit' { @('LICENSE') }
        'other' { @('LICENSE', 'NOTICE') }
        'other-noncommercial' { @('LICENSE', 'NOTICE') }
        'qwen-research' { @('LICENSE', 'NOTICE') }
        'creativeml-openrail-m' { @('LICENSE') }
        default { @('LICENSE') }
    })

    $manifest = [pscustomobject]@{
        schemaVersion  = 1
        entryId        = $id
        title          = $planRow.title
        mirrorRepo     = $planRow.mirrorRepo
        mirrorRevision = $null          # filled in after the first upload (must be an immutable commit)
        generatedAtUtc = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
        sensitive      = [bool]::Parse($planRow.sensitive)
        gated          = $(if ($planRow.gate) { $true } else { $false })
        gateReason     = if ($planRow.gate) { $planRow.gate } else { $null }
        license        = [pscustomobject]@{
            id    = $licenseId
            name  = $licenseId
            url   = $null               # must be filled with the publisher's terms URL before upload
            files = $licenseFiles
        }
        files          = $manifestFiles
    }

    $targetPath = Join-Path $OutDir ("{0}.json" -f $id)
    $manifest | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $targetPath -Encoding UTF8
    $manifests.Add($manifest)
    Write-Host ("manifest: {0} ({1} file(s), gated={2})" -f $id, $manifestFiles.Count, $manifest.gated)
}

# ------------------------------------------------------------------------------------------------
# Index + summary.
# ------------------------------------------------------------------------------------------------
# NOTE: build the summary collections outside the hashtable literal. Windows PowerShell 5.1 throws
# "Argument types do not match" when a generic List is unrolled by @(...) inside a hashtable value.
$entrySummaries = New-Object System.Collections.Generic.List[object]
foreach ($manifest in $manifests) {
    $entrySummaries.Add([pscustomobject]@{
            entryId    = $manifest.entryId
            mirrorRepo = $manifest.mirrorRepo
            gated      = $manifest.gated
            sensitive  = $manifest.sensitive
            fileCount  = $manifest.files.Count
            sizeBytes  = ($manifest.files | Measure-Object -Property sizeBytes -Sum).Sum
        })
}

$index = [pscustomobject]@{
    schemaVersion  = 1
    generatedAtUtc = (Get-Date).ToUniversalTime().ToString('yyyy-MM-ddTHH:mm:ssZ')
    entryCount     = $manifests.Count
    skippedCount   = $skipped.Count
    entries        = $entrySummaries
    skipped        = $skipped
}
$indexPath = Join-Path $OutDir 'index.json'
$index | ConvertTo-Json -Depth 8 | Set-Content -LiteralPath $indexPath -Encoding UTF8

Write-Host ''
Write-Host ("manifests written : {0}" -f $manifests.Count)
Write-Host ("skipped           : {0}" -f $skipped.Count)
foreach ($item in $skipped) {
    Write-Host ("  {0,-38} {1}" -f $item.id, $item.reason) -ForegroundColor Yellow
}
Write-Host ("index             : {0}" -f $indexPath)
Write-Host ("download staging  : {0} (used only with -Download)" -f $StagingDir)
exit 0
