<#
.SYNOPSIS
    SP-MODEL-CATALOG: build the mirror upload plan from the recommended-model catalog.

.DESCRIPTION
    Reads the Kotlin recommendation catalog (core/download ... ModelScopeRecommendationCatalogPart1/2/3.kt),
    derives one row per catalog entry, and writes a sorted "what would we mirror" CSV.

    The catalog is the source of truth for identity (entry id, repo, revision, artifact name,
    pinned size/sha256, license and sensitivity markers). An optional inventory CSV from an audit
    run can enrich the rows with measured license / access verdicts; when it is absent the row is
    marked `unknown` instead of inventing a value.

    Every row carries `skipReason` so an entry that cannot be mirrored (upstream 401, no published
    artifact, release-asset-only weights, helper-built component list) is reported rather than
    silently dropped. Nothing here writes to a remote.

.PARAMETER CatalogRoot
    Directory holding the *_CatalogPart*.kt files plus ModelScopeCatalogConstants.kt.

.PARAMETER InventoryCsv
    Optional audit inventory CSV (id, provider, repo, revision, matchedPath, sizeBytes, license,
    licenseVerdict, sensitive, listHttp, canMirror). Defaults to build\tmp\mirror-inventory.csv.

.PARAMETER OutDir
    Output directory. Default: <repo>\build\tmp\model-mirror.

.PARAMETER ProbeAccess
    Also HEAD the primary artifact over HTTP and record the status code. Off by default so the
    plan step stays deterministic and offline.

.PARAMETER Org
    Target organization used for the mirror repo name (default: mca-models).

.EXAMPLE
    .\scripts\model-mirror\plan.ps1

.EXAMPLE
    .\scripts\model-mirror\plan.ps1 -ProbeAccess -Org my-org
#>
[CmdletBinding()]
param(
    [string] $CatalogRoot,
    [string] $InventoryCsv,
    [string] $OutDir,
    [switch] $ProbeAccess,
    [string] $Org = 'mca-models'
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
if (-not $CatalogRoot) {
    $CatalogRoot = Join-Path $repo 'core\download\src\main\java\com\muyuchat\core\download'
}
if (-not $OutDir) {
    $OutDir = Join-Path $repo 'build\tmp\model-mirror'
}
if (-not (Test-Path -LiteralPath $CatalogRoot)) {
    throw "catalog root not found: $CatalogRoot"
}
New-Item -ItemType Directory -Force -Path $OutDir | Out-Null

# ------------------------------------------------------------------------------------------------
# 1. Parse the Kotlin catalog.
# ------------------------------------------------------------------------------------------------
$partFiles = Get-ChildItem -LiteralPath $CatalogRoot -Filter 'ModelScopeRecommendationCatalogPart*.kt' |
    Sort-Object Name
if (-not $partFiles) {
    throw "no ModelScopeRecommendationCatalogPart*.kt under $CatalogRoot"
}

# Revision constants are referenced by name (e.g. QWEN35_08B_MNN36_REVISION); resolve them so the
# plan prints a real immutable revision instead of a Kotlin identifier.
$revisionMap = @{}
foreach ($file in @(
        (Join-Path $CatalogRoot 'ModelScopeCatalogConstants.kt'),
        (Join-Path $CatalogRoot 'ModelScopeCatalogRecommendations.kt')
    )) {
    if (-not (Test-Path -LiteralPath $file)) { continue }
    foreach ($m in [regex]::Matches((Get-Content -LiteralPath $file -Raw -Encoding UTF8), 'const val ([A-Z0-9_]+) = "([^"]+)"')) {
        $revisionMap[$m.Groups[1].Value] = $m.Groups[2].Value
    }
}

function Get-Field {
    param([string] $Text, [string] $Name)
    $m = [regex]::Match($Text, [regex]::Escape($Name) + '\s*=\s*"([^"]*)"')
    if ($m.Success) { return $m.Groups[1].Value }
    return $null
}

function Get-NumericField {
    param([string] $Text, [string] $Name)
    $m = [regex]::Match($Text, [regex]::Escape($Name) + '\s*=\s*([0-9][0-9_]*)\s*L?')
    if ($m.Success) { return [long]($m.Groups[1].Value -replace '_', '') }
    return 0L
}

function Get-EnumField {
    param([string] $Text, [string] $Name)
    $m = [regex]::Match($Text, [regex]::Escape($Name) + '\s*=\s*(?:[A-Za-z0-9_.]+\.)?([A-Za-z0-9_]+)')
    if ($m.Success) { return $m.Groups[1].Value }
    return $null
}

function Get-TagList {
    param([string] $Text)
    $m = [regex]::Match($Text, 'tags\s*=\s*listOf\(([^)]*)\)')
    if (-not $m.Success) { return @() }
    return @([regex]::Matches($m.Groups[1].Value, '"([^"]+)"') | ForEach-Object { $_.Groups[1].Value })
}

function Get-BlockList {
    param([string] $Text, [string] $Opener)
    # Each `<Opener>...(...)` body, paren-balanced, so nested component blocks stay intact.
    $blocks = New-Object System.Collections.Generic.List[string]
    $index = 0
    while ($true) {
        $start = $Text.IndexOf($Opener, $index, [System.StringComparison]::Ordinal)
        if ($start -lt 0) { break }
        $open = $Text.IndexOf('(', $start)
        if ($open -lt 0) { break }
        $depth = 0
        $end = -1
        for ($i = $open; $i -lt $Text.Length; $i++) {
            $ch = $Text[$i]
            if ($ch -eq '(') { $depth++ }
            elseif ($ch -eq ')') {
                $depth--
                if ($depth -eq 0) { $end = $i; break }
            }
        }
        if ($end -lt 0) { break }
        $blocks.Add($Text.Substring($open + 1, $end - $open - 1))
        $index = $end + 1
    }
    return $blocks
}

function Resolve-Revision {
    param([string] $Raw)
    if (-not $Raw) { return 'master' }
    if ($revisionMap.ContainsKey($Raw)) { return $revisionMap[$Raw] }
    $m = [regex]::Match($Raw, '\b([A-Z0-9_]+)\b')
    if ($m.Success -and $revisionMap.ContainsKey($m.Groups[1].Value)) { return $revisionMap[$m.Groups[1].Value] }
    return $Raw
}

# Component lists built by Kotlin helper functions are not readable from the catalog text.  These
# markers mean "the file list exists in code, not in data": the plan reports it instead of guessing.
$helperComponentMarkers = @(
    'qwenImage21MnnComponents()',
    'stableDiffusion15MnnComponents()',
    'sanaEditV2MnnComponents()',
    'qwen35CommunityMnnComponents(',
    'gemmaTextOnlyMnnComponents()',
    'MnnModelBundleSpec('
)

$componentOpeners = @('ImageEngineBundleComponentSpec(', 'VisionModelBundleComponentSpec(')

$entries = New-Object System.Collections.Generic.List[object]
foreach ($file in $partFiles) {
    $text = Get-Content -LiteralPath $file.FullName -Raw -Encoding UTF8
    $blocks = Get-BlockList -Text $text -Opener 'ModelScopeRecommendedModel('
    Write-Verbose ("{0}: {1} catalog entries" -f $file.Name, $blocks.Count)
    foreach ($block in $blocks) {
        $entryId = Get-Field -Text $block -Name 'id'
        if (-not $entryId) { continue }

        $provider = Get-EnumField -Text $block -Name 'provider'
        if (-not $provider) { $provider = 'MODELSCOPE' }
        $entryRepo = Get-Field -Text $block -Name 'repoId'
        $entryRevision = Resolve-Revision (Get-Field -Text $block -Name 'revision')

        # Explicit component blocks (listOf(ImageEngineBundleComponentSpec(...)) and vision specs).
        $fileSpecs = New-Object System.Collections.Generic.List[object]
        foreach ($opener in $componentOpeners) {
            foreach ($cb in (Get-BlockList -Text $block -Opener $opener)) {
                $fileSpecs.Add([pscustomobject]@{
                        repoId  = Get-Field -Text $cb -Name 'repoId'
                        revision = Resolve-Revision (Get-Field -Text $cb -Name 'revision')
                        path    = Get-Field -Text $cb -Name 'fileName'
                        size    = Get-NumericField -Text $cb -Name 'expectedSizeBytes'
                        sha256  = Get-Field -Text $cb -Name 'sha256'
                    })
            }
        }
        # Pinned remote-bundle variants (the MediaTek card): each variant is one archive.
        foreach ($vb in (Get-BlockList -Text $block -Opener 'ImageEngineRemoteBundleVariant(')) {
            $fileSpecs.Add([pscustomobject]@{
                    repoId   = $entryRepo
                    revision = Resolve-Revision (Get-Field -Text $vb -Name 'revision')
                    path     = Get-Field -Text $vb -Name 'file'
                    size     = Get-NumericField -Text $vb -Name 'sizeBytes'
                    sha256   = Get-Field -Text $vb -Name 'sha256'
                })
        }
        # Vision-bundle helper calls still name their two files as literals.
        foreach ($name in @('mainFileName', 'projectorFileName')) {
            $value = Get-Field -Text $block -Name $name
            if ($value) {
                $fileSpecs.Add([pscustomobject]@{
                        repoId   = $entryRepo
                        revision = $entryRevision
                        path     = $value
                        size     = 0L
                        sha256   = $null
                    })
            }
        }

        if ($fileSpecs.Count -eq 0 -and (Get-Field -Text $block -Name 'recommendedFileName')) {
            $fileSpecs.Add([pscustomobject]@{
                    repoId   = $entryRepo
                    revision = $entryRevision
                    path     = (Get-Field -Text $block -Name 'recommendedFileName')
                    size     = 0L
                    sha256   = $null
                })
        }

        $helperBuilt = $false
        foreach ($marker in $helperComponentMarkers) {
            if ($block.Contains($marker)) { $helperBuilt = $true; break }
        }

        # A bundle helper call (sd15QnnBundle / sdxlQnnBundle / gen5QnnBundle) pins the primary
        # archive inline as fileName + expectedSizeBytes, so it is one explicit file.
        $primarySize = Get-NumericField -Text $block -Name 'expectedSizeBytes'

        $sizeBytes = 0L
        $sizeSource = 'unknown-catalog'
        $distinct = @{}
        foreach ($spec in $fileSpecs) {
            if ($spec.size -le 0L) { continue }
            $key = "$($spec.repoId)|$($spec.path)|$($spec.size)"
            if ($distinct.ContainsKey($key)) { continue }
            $distinct[$key] = $true
            $sizeBytes += [long]$spec.size
        }
        if ($sizeBytes -gt 0L) {
            $sizeSource = 'catalog-component-pins'
        } elseif ($primarySize -gt 0L) {
            $sizeBytes = [long]$primarySize
            $sizeSource = 'catalog-primary-pin'
        }

        $entries.Add([pscustomobject]@{
                id           = $entryId
                title        = Get-Field -Text $block -Name 'title'
                part         = $file.Name
                provider     = $provider
                repoId       = $entryRepo
                revision     = $entryRevision
                primaryPath  = Get-Field -Text $block -Name 'recommendedFileName'
                chatRuntime  = Get-EnumField -Text $block -Name 'chatRuntime'
                status       = Get-EnumField -Text $block -Name 'status'
                downloadable = -not $block.Contains('downloadable = false')
                tags         = (Get-TagList -Text $block)
                sizeBytes    = $sizeBytes
                sizeSource   = $sizeSource
                fileSpecs    = $fileSpecs
                helperBuilt  = $helperBuilt
            })
    }
}

Write-Host ("catalog entries: {0} from {1} file(s)" -f $entries.Count, $partFiles.Count)

# ------------------------------------------------------------------------------------------------
# 2. Optional enrichment from a measured inventory CSV.
# ------------------------------------------------------------------------------------------------
$inventory = @{}
if (-not $InventoryCsv) {
    $candidate = Join-Path $repo 'build\tmp\mirror-inventory.csv'
    if (Test-Path -LiteralPath $candidate) { $InventoryCsv = $candidate }
}
if ($InventoryCsv -and (Test-Path -LiteralPath $InventoryCsv)) {
    foreach ($row in (Import-Csv -LiteralPath $InventoryCsv)) { $inventory[$row.id] = $row }
    Write-Host ("inventory rows merged: {0} ({1})" -f $inventory.Count, $InventoryCsv)
} else {
    Write-Host 'inventory CSV: not found (license/sensitivity stay unverified)'
}

# ------------------------------------------------------------------------------------------------
# 3. Classify every entry: mirrorable, gated, or a concrete skip reason.
# ------------------------------------------------------------------------------------------------
$releaseAssetIds = @(
    'qwen3_vl_4b_qairt_w4a16', 'qwen3_06b_qairt_w4a16', 'qwen3_4b_2507_qairt_w4a16',
    'qwen3_8b_qairt_w4a16', 'qwen25_vl_7b_qairt_w4a16',
    'qualcomm_sd15_gen5_qnn', 'qualcomm_sd21_gen5_qnn', 'qualcomm_controlnet_canny_gen5_qnn'
)

function Test-Sensitive {
    param([object] $Entry, [object] $InventoryRow)
    if ($InventoryRow -and $InventoryRow.canMirror -eq 'no-content-policy') { return $true }
    $haystack = (@($Entry.id, $Entry.title, $Entry.repoId) + $Entry.tags) -join ' '
    return $haystack -match 'uncensored|abliterated|nsfw'
}

function Get-License {
    param([object] $Entry, [object] $InventoryRow)
    if ($InventoryRow -and $InventoryRow.license) {
        $measured = [string]$InventoryRow.license
        if ($measured -match '^unknown') { return 'unknown' }
        return $measured
    }
    if ($Entry.tags -contains '非商业许可') { return 'other-noncommercial' }
    if ($Entry.tags -contains 'Qwen Research License') { return 'qwen-research' }
    return 'unknown'
}

$plan = New-Object System.Collections.Generic.List[object]
foreach ($entry in $entries) {
    $row = $inventory[$entry.id]
    $sensitive = Test-Sensitive -Entry $entry -InventoryRow $row
    $license = Get-License -Entry $entry -InventoryRow $row
    $tokenRequired = ($entry.tags -contains '需要 HF Token') -or
        ($null -ne $row -and $row.canMirror -eq 'no-link')

    $skip = $null
    $gate = $null
    if ($tokenRequired) {
        $skip = 'upstream-401: publisher requires an accepted license and a token; anonymous listing/download is HTTP 401'
    } elseif (-not $entry.primaryPath -and -not $entry.helperBuilt) {
        $skip = 'artifact-absent: catalog has no recommendedFileName and the publisher ships no matching file'
    } elseif ($entry.id -in $releaseAssetIds) {
        $skip = 'release-asset: weights live in the publisher release_assets.json / S3 assets, not in the repository'
    } elseif ($entry.helperBuilt) {
        $skip = 'components-unknown: the component file list is built by Kotlin helper functions'
    } elseif ($sensitive) {
        $gate = 'sensitive: gated repository required; never public'
    } elseif ($license -eq 'unknown' -or -not $license) {
        $skip = 'license-unverified: the publisher declares no license; a human must decide before redistribution'
    } elseif ($license -eq 'creativeml-openrail-m') {
        $gate = 'license-restricted: CreativeML OpenRAIL-M needs the license text shipped with the weights'
    } elseif ($license -eq 'other-noncommercial' -or $license -eq 'qwen-research' -or $license -eq 'other') {
        $gate = 'license-noncommercial: non-commercial / research-only terms; gated repository with LICENSE + NOTICE required'
    }

    $probeStatus = ''
    $probeHost = ''
    if ($ProbeAccess -and -not $skip -and $entry.primaryPath) {
        $repoPath = (($entry.repoId -split '/') | ForEach-Object { [uri]::EscapeDataString($_) }) -join '/'
        $revPath = [uri]::EscapeDataString($entry.revision)
        $filePath = (($entry.primaryPath -split '/') | ForEach-Object { [uri]::EscapeDataString($_) }) -join '/'
        $hosts = if ($entry.provider -eq 'HUGGING_FACE') {
            @('https://hf-mirror.com', 'https://huggingface.co')
        } else {
            @('https://www.modelscope.cn', 'https://modelscope.cn')
        }
        foreach ($hostName in $hosts) {
            $url = if ($entry.provider -eq 'HUGGING_FACE') {
                "$hostName/$repoPath/resolve/$revPath/$filePath"
            } else {
                "$hostName/models/$repoPath/resolve/$revPath/$filePath"
            }
            try {
                $response = Invoke-WebRequest -Uri $url -Method Head -TimeoutSec 25 -UseBasicParsing -ErrorAction Stop
                $probeStatus = [string][int]$response.StatusCode
                $probeHost = $hostName
                break
            } catch {
                $probeStatus = if ($_.Exception.Response) {
                    [string][int]$_.Exception.Response.StatusCode
                } else {
                    'ERR'
                }
                $probeHost = $hostName
                if ($probeStatus -eq '401' -or $probeStatus -eq '403') { break }
            }
        }
        if ($probeStatus -eq '401' -or $probeStatus -eq '403') {
            $skip = "upstream-auth: probe returned HTTP $probeStatus"
        } elseif ($probeStatus -eq '404') {
            $skip = 'artifact-absent: probe returned HTTP 404 for the declared file name'
        }
    }

    $plan.Add([pscustomobject]@{
            id            = $entry.id
            title         = $entry.title
            provider      = $entry.provider
            repoId        = $entry.repoId
            revision      = $entry.revision
            primaryPath   = $entry.primaryPath
            sizeBytes     = $entry.sizeBytes
            sizeGiB       = if ($entry.sizeBytes -gt 0L) { [math]::Round(($entry.sizeBytes / 1GB), 2) } else { $null }
            sizeSource    = $entry.sizeSource
            license       = $license
            sensitive     = $sensitive
            tokenRequired = $tokenRequired
            gate          = $gate
            skipReason    = $skip
            probeStatus   = $probeStatus
            probeHost     = $probeHost
            fileCount     = $entry.fileSpecs.Count
            files         = $entry.fileSpecs
            mirrorRepo    = ("{0}/mca-{1}" -f $Org, $entry.id)
            status        = $entry.status
            part          = $entry.part
        })
}

# ------------------------------------------------------------------------------------------------
# 4. Order: mirrorable (known size first, largest first) -> gated -> skipped.
# ------------------------------------------------------------------------------------------------
function Sort-BySizeThenId {
    param([object[]] $Items)
    # Entries whose catalog text pins no size are resolved by manifest.ps1; keep them after the
    # sized ones so the first uploads are the ones whose byte count is already proven.
    $known = @($Items | Where-Object { $_.sizeBytes -gt 0L } | Sort-Object -Property sizeBytes -Descending)
    $unknown = @($Items | Where-Object { $_.sizeBytes -le 0L } | Sort-Object -Property id)
    return @($known) + @($unknown)
}

$ordered = @(
    (Sort-BySizeThenId -Items @($plan | Where-Object { -not $_.skipReason -and -not $_.gate }))
    (Sort-BySizeThenId -Items @($plan | Where-Object { -not $_.skipReason -and $_.gate }))
    @($plan | Where-Object { $_.skipReason } | Sort-Object -Property id)
)
for ($i = 0; $i -lt $ordered.Count; $i++) {
    $ordered[$i] | Add-Member -NotePropertyName rank -NotePropertyValue ($i + 1) -Force
}

$csvPath = Join-Path $OutDir 'plan.csv'
$filesCsvPath = Join-Path $OutDir 'plan-files.csv'
$ordered | Select-Object rank, id, title, provider, repoId, revision, primaryPath, fileCount, sizeBytes,
sizeGiB, sizeSource, license, sensitive, tokenRequired, gate, skipReason, probeStatus, probeHost,
mirrorRepo, status, part | Export-Csv -LiteralPath $csvPath -NoTypeInformation -Encoding UTF8

$fileRows = foreach ($item in $ordered) {
    foreach ($f in $item.files) {
        [pscustomobject]@{
            rank      = $item.rank
            entryId   = $item.id
            provider  = $item.provider
            mirrorRepo = $item.mirrorRepo
            repoId    = $f.repoId
            revision  = $f.revision
            path      = $f.path
            sizeBytes = $f.size
            sha256    = $f.sha256
        }
    }
}
$fileRows | Export-Csv -LiteralPath $filesCsvPath -NoTypeInformation -Encoding UTF8
$summary += ('file rows : {0}' -f @($fileRows).Count)

$mirrorable = @($ordered | Where-Object { -not $_.skipReason -and -not $_.gate })
$gated = @($ordered | Where-Object { -not $_.skipReason -and $_.gate })
$skipped = @($ordered | Where-Object { $_.skipReason })
$knownBytes = ($mirrorable | Measure-Object -Property sizeBytes -Sum).Sum
$unknownSize = @($mirrorable | Where-Object { $_.sizeBytes -le 0L }).Count
$sensitiveTotal = @($ordered | Where-Object { $_.sensitive }).Count

$summary = @(
    'SP-MODEL-CATALOG mirror plan',
    ("catalog entries          : {0}" -f $ordered.Count),
    ("mirrorable (public)      : {0}  (known size {1} bytes = {2} GiB; {3} need manifest size resolution)" -f $mirrorable.Count, $knownBytes, [math]::Round(($knownBytes / 1GB), 2), $unknownSize),
    ("gated (vetted access)    : {0}" -f $gated.Count),
    ("skipped                  : {0}" -f $skipped.Count),
    ("sensitive entries flagged: {0}" -f $sensitiveTotal),
    '',
    'skip reasons:'
)
foreach ($group in ($skipped | Group-Object -Property { ($_.skipReason -split ':')[0] })) {
    $summary += ("  {0,-24} {1}" -f $group.Name, $group.Count)
}
$summary += ''
$summary += 'public mirror candidates (known size first; size? comes from manifest.ps1):'
for ($i = 0; $i -lt [math]::Min(12, $mirrorable.Count); $i++) {
    $item = $mirrorable[$i]
    $sizeText = if ($null -ne $item.sizeGiB) { "$($item.sizeGiB) GiB" } else { 'size?' }
    $summary += ("  {0,2}. {1,-38} {2,9}  {3,-13} {4} file(s)" -f ($i + 1), $item.id, $sizeText, $item.license, $item.fileCount)
}
$summary += ''
$summary += ("plan csv : {0}" -f $csvPath)
$summary += ("files csv: {0}" -f $filesCsvPath)

$summaryPath = Join-Path $OutDir 'plan-summary.txt'
$summary | Set-Content -LiteralPath $summaryPath -Encoding UTF8
$summary | Write-Host

if ($skipped.Count -gt 0) {
    Write-Host ''
    Write-Host 'skipped entries (reported, never guessed):' -ForegroundColor Yellow
    foreach ($item in $skipped) {
        Write-Host ("  {0,-38} {1}" -f $item.id, $item.skipReason)
    }
}
if ($gated.Count -gt 0) {
    Write-Host ''
    Write-Host 'gated entries (need a vetted, gated repository):' -ForegroundColor Yellow
    foreach ($item in $gated) {
        Write-Host ("  {0,-38} {1}" -f $item.id, $item.gate)
    }
}

Write-Host ("`nplan written: {0}" -f $csvPath) -ForegroundColor Green
exit 0
