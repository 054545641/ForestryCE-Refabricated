param(
    [int[]]$Modules = (0..7),
    [switch]$Clients,
    [switch]$Vulkan,
    [switch]$DedicatedServers,
    [switch]$Persistence,
    [switch]$Datagen,
    [switch]$Offline,
    [switch]$Multiplayer,
    [string]$EulaFrom = 'run/fabric-26.2/server-7/eula.txt',
    [string]$RuntimeManifest = '.local/f3-production/runtime/manifest.json',
    [string]$Python = 'python',
    [int]$LossSeed = 262,
    [ValidateSet(0, 2, 4, 6)][int]$PlayerLimit = 6,
    [ValidateRange(2, 16)][int]$StressRounds = 5
)

$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent $PSScriptRoot
$logRoot = Join-Path $repoRoot '.local/f3-validation'
New-Item -ItemType Directory -Path $logRoot -Force | Out-Null
$results = [System.Collections.Generic.List[object]]::new()
$summary = Join-Path $logRoot 'results.json'
if (Test-Path -LiteralPath $summary) { Remove-Item -LiteralPath $summary }

function Invoke-F3Check([string]$Name, [string[]]$GradleArguments, [string[]]$Markers) {
    $log = Join-Path $logRoot "$Name.log"
    $arguments = $GradleArguments + @('--console=plain')
    if ($Offline) { $arguments += '--offline' }
    Write-Host "Running $Name; log: $log"
    & (Join-Path $repoRoot 'gradlew-fabric.bat') @arguments *> $log
    if ($LASTEXITCODE -ne 0) { Get-Content -LiteralPath $log -Tail 45; throw "$Name failed" }
    $text = Get-Content -LiteralPath $log -Raw
    foreach ($marker in $Markers) {
        if (-not $text.Contains($marker)) { throw "$Name did not reach required checkpoint: $marker" }
    }
    if ($text -match "Couldn't parse|Error loading recipe|Failed to load registries|Missing (item model|textures in model).*forestry|Registry 'forestry:.*was empty after loading|Unknown registry key.*forestry|Failed to parse.*forestry|Failed to load blockstate.*forestry|Missing model for variant:.*forestry|Error loading item model.*forestry|Unable to bake.*forestry|Missing referenced model.*forestry") {
        throw "$Name reported a Forestry resource or registry error; inspect $log"
    }
    $entry = [ordered]@{ name = $Name; arguments = $arguments; passed = $true; log = $log; sha256 = (Get-FileHash -LiteralPath $log -Algorithm SHA256).Hash.ToLowerInvariant() }
    if ($Name -eq 'multiplayer') {
        $cases = [ordered]@{}
        foreach ($case in 'pair', 'rejoin', 'concurrent', 'jitter', 'burst', 'stress', 'features') {
            $outcome = [regex]::Matches($text, "(?m)^FORESTRY_MULTIPLAYER_(PASSED|SKIPPED) $case\b[^\r\n]*")
            if ($outcome.Count -ne 1) { throw "Missing or duplicate multiplayer result for $case" }
            $cases[$case] = $outcome[0].Groups[1].Value.ToLowerInvariant()
        }
        $entry.cases = $cases
        if ($text -match '(?m)^Multiplayer report: ([^\r\n]+)') { $entry.report = $Matches[1] }
        if ($text -match '(?m)^FORESTRY_MULTIPLAYER_DOWNSIZED ([^\r\n]+)') { $entry.downsized = $Matches[1] }
        if ($cases.Values -contains 'skipped') {
            $entry.passed = $null
            $entry.status = if ($cases.Values -contains 'passed') { 'partial' } else { 'skipped' }
        } else {
            $entry.status = 'passed'
        }
    }
    $results.Add($entry)
    ConvertTo-Json -InputObject @($results.ToArray()) -Depth 5 | Set-Content -LiteralPath $summary -Encoding utf8
    if ($Name -eq 'multiplayer') { Write-Host "$Name $($entry.status)" } else { Write-Host "$Name passed" }
}

Push-Location $repoRoot
try {
    Invoke-F3Check 'build' @('build', 'gametestClasses') @('FORESTRY_F3_FOUR_JARS_VERIFIED', 'BUILD SUCCESSFUL')
    if ($Datagen) { Invoke-F3Check 'datagen' @('checkFabricDatagen') @('FORESTRY_F3_DATAGEN_VERIFIED', 'BUILD SUCCESSFUL') }
    foreach ($mask in $Modules) {
        if ($mask -lt 0 -or $mask -gt 7) { throw 'Modules must be masks between 0 and 7' }
        Invoke-F3Check "gametest-$mask" @('runGameTest', "-PforestryModules=$mask", '-PwithJade=false', '-PwithJei=false') @('required tests passed', 'FORESTRY_F2_REGISTERED')
    }
    if ($Clients) {
        foreach ($mask in @(0, 7)) {
            Invoke-F3Check "client-$mask" @('runClientGameTest', "-PforestryModules=$mask") @('FORESTRY_F2_ITEM_MODELS_VERIFIED', 'FORESTRY_F3_CLIENT_UI_JEI_RENDER_PASSED', 'FORESTRY_F2_CLIENT_TEST_PASSED', 'FORESTRY_F2_RELOAD_RECONNECT_PASSED')
        }
    }
    if ($Vulkan) {
        Invoke-F3Check 'client-7-vulkan' @('runClientGameTest', '-PforestryModules=7', '-PforestryGraphics=vulkan') @('FORESTRY_F2_ITEM_MODELS_VERIFIED', 'FORESTRY_F3_CLIENT_UI_JEI_RENDER_PASSED', 'FORESTRY_F2_RELOAD_RECONNECT_PASSED')
    }
    if ($Persistence) {
        Invoke-F3Check 'persistence-seed' @('runGameTest', '-PpersistencePhase=seed', '-PwithJade=false', '-PwithJei=false') @('FORESTRY_F2_PERSISTENCE_SEEDED', 'BUILD SUCCESSFUL')
        Invoke-F3Check 'persistence-verify' @('runGameTest', '-PpersistencePhase=verify', '-PwithJade=false', '-PwithJei=false') @('FORESTRY_F2_PERSISTENCE_VERIFIED', 'BUILD SUCCESSFUL')
    }
    if ($DedicatedServers) {
        foreach ($mask in @(0, 7)) {
            $eula = Join-Path $repoRoot "run/fabric-26.2/server-$mask/eula.txt"
            if (-not (Test-Path -LiteralPath $eula) -or (Get-Content -LiteralPath $eula -Raw) -notmatch '(?m)^eula=true\s*$') {
                throw "Read and accept the Minecraft EULA yourself in $eula before running dedicated-server validation."
            }
            Invoke-F3Check "server-$mask" @('runServer', "-PforestryModules=$mask", '-PserverAutoExit=true', '-PwithJade=false', '-PwithJei=false') @('FORESTRY_F2_SERVER_READY', 'All dimensions are saved', 'BUILD SUCCESSFUL')
        }
    }
    if ($Multiplayer) {
        Invoke-F3Check 'multiplayer' @('checkFabricMultiplayer', "-PforestryEula=$EulaFrom",
            "-PforestryRuntimeManifest=$RuntimeManifest", "-PforestryPython=$Python", "-PforestryLossSeed=$LossSeed",
            "-PforestryPlayerLimit=$PlayerLimit", "-PforestryStressRounds=$StressRounds") @('BUILD SUCCESSFUL')
    }
    ConvertTo-Json -InputObject @($results.ToArray()) -Depth 5 | Set-Content -LiteralPath $summary -Encoding utf8
    Write-Host "F3 checks completed. Evidence: $summary"
} finally { Pop-Location }
