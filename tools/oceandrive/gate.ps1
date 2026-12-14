<#
.SYNOPSIS
Oceandrive fork - local approval gate (gate 2, alongside the GitHub sync PR).

.DESCRIPTION
Commands:
  check    Fetch upstream/main and origin/main; list new upstream commits, diffstat and gate PRs.
  prepare  Merge upstream/main into a local branch local-sync/upstream-<sha> (nothing is pushed).
  approve  Push the reviewed local sync branch to origin/main (triggers the Release workflow).
  reject   Abort/delete local sync branch(es).
  status   Show local sync branches, pending merge state and GitHub gate PRs.

Examples:
  powershell -File tools/oceandrive/gate.ps1 check
  powershell -File tools/oceandrive/gate.ps1 prepare
  powershell -File tools/oceandrive/gate.ps1 approve
  powershell -File tools/oceandrive/gate.ps1 reject
#>
param(
    [Parameter(Position = 0)]
    [ValidateSet('check', 'prepare', 'approve', 'reject', 'status')]
    [string]$Command = 'check'
)

$ErrorActionPreference = 'Stop'
$UpstreamRepo = 'yash-srivastava/Overdrive-release'
$ForkRepo = 'johnnykennedycr/Oceandrive'
$UpstreamUrl = "https://github.com/$UpstreamRepo.git"
$SyncPrefix = 'local-sync/upstream-'

function Fail([string]$Message) {
    Write-Host "ERRO: $Message" -ForegroundColor Red
    exit 1
}

function Enter-RepoRoot {
    $root = (& git rev-parse --show-toplevel 2>$null)
    if ($LASTEXITCODE -ne 0 -or -not $root) { Fail 'Rode este script dentro do clone do fork.' }
    Set-Location $root
}

function Ensure-UpstreamRemote {
    $remotes = @(& git remote)
    if ($remotes -notcontains 'upstream') { & git remote add upstream $UpstreamUrl }
    else { & git remote set-url upstream $UpstreamUrl }
}

function Get-SyncBranches {
    return @(& git for-each-ref --format='%(refname:short)' "refs/heads/$SyncPrefix*")
}

function Show-GatePrs {
    try {
        $json = & gh pr list -R $ForkRepo --state all --limit 50 --json number,state,title,url,labels 2>$null
        if ($LASTEXITCODE -ne 0) { Write-Host '  (gh CLI indisponivel)'; return }
        $prs = @()
        if ($json) {
            $all = @($json | ConvertFrom-Json)
            $prs = @($all | Where-Object { @($_.labels | ForEach-Object { $_.name }) -contains 'upstream-sync' })
        }
        if ($prs.Count -eq 0) { Write-Host '  (nenhum)' }
        else { $prs | ForEach-Object { Write-Host "  #$($_.number) [$($_.state)] $($_.title) - $($_.url)" } }
    } catch {
        Write-Host '  (gh CLI indisponivel)'
    }
}

function Fetch-UpstreamAndOrigin {
    Ensure-UpstreamRemote
    & git fetch --no-tags upstream main
    if ($LASTEXITCODE -ne 0) { Fail 'git fetch upstream falhou.' }
    & git fetch --no-tags origin main
    if ($LASTEXITCODE -ne 0) { Fail 'git fetch origin falhou.' }
}

Enter-RepoRoot

if ($Command -eq 'check') {
    Fetch-UpstreamAndOrigin
    $sha = (& git rev-parse upstream/main).Trim()
    $short = $sha.Substring(0, 7)
    $mainSha = (& git rev-parse origin/main).Trim()
    Write-Host "Upstream main: $sha"
    Write-Host "Fork main:     $mainSha"
    & git merge-base --is-ancestor $sha $mainSha
    if ($LASTEXITCODE -eq 0) {
        Write-Host "Em dia: main ja contem o upstream $short." -ForegroundColor Green
    } else {
        $base = (& git merge-base $mainSha $sha).Trim()
        $count = (& git rev-list --count "$base..$sha").Trim()
        Write-Host "Novidades do upstream: $count commit(s) ainda nao aplicados em main ($short):" -ForegroundColor Yellow
        & git log --oneline --no-decorate "$base..$sha"
        Write-Host ''
        Write-Host 'Arquivos alterados no upstream:'
        & git diff --stat "$base..$sha"
    }
    try {
        $assets = & gh release view braveheart -R $UpstreamRepo --json assets --jq '.assets[].name' 2>$null
        if ($LASTEXITCODE -eq 0 -and $assets) {
            Write-Host ''
            Write-Host "Release braveheart do upstream: $($assets -join ', ')"
        }
        Write-Host ''
        Write-Host 'PRs do gate no GitHub (label upstream-sync):'
        Show-GatePrs
    } catch {}
    Write-Host ''
    Write-Host 'Proximo passo (se quiser preparar o merge local): powershell -File tools/oceandrive/gate.ps1 prepare'
    exit 0
}

if ($Command -eq 'prepare') {
    Fetch-UpstreamAndOrigin
    $dirty = @(& git status --porcelain)
    if ($dirty.Count -gt 0) { Fail 'Working tree sujo. Faca commit ou stash antes de prepare.' }
    if (Test-Path '.git\MERGE_HEAD') { Fail 'Ja existe um merge em andamento. Resolva e faca commit, ou rode reject antes.' }
    $sha = (& git rev-parse upstream/main).Trim()
    $short = $sha.Substring(0, 7)
    $mainSha = (& git rev-parse origin/main).Trim()
    & git merge-base --is-ancestor $sha $mainSha
    if ($LASTEXITCODE -eq 0) {
        Write-Host "Em dia: main ja contem o upstream $short. Nada a preparar." -ForegroundColor Green
        exit 0
    }
    $branch = "$SyncPrefix$short"
    & git checkout -B $branch $mainSha
    if ($LASTEXITCODE -ne 0) { Fail 'git checkout da branch de sync falhou.' }
    Write-Host "Mesclando upstream/main ($short) em $branch ..."
    & git merge --no-ff $sha -m "Merge upstream ${UpstreamRepo}@${short} into main"
    if ($LASTEXITCODE -ne 0) {
        Write-Host 'CONFLITO no merge. Arquivos em conflito:' -ForegroundColor Red
        & git diff --name-only --diff-filter=U
        Write-Host ''
        Write-Host 'Resolva os conflitos, rode git add <arquivos> e git commit. Depois revise e use:'
        Write-Host '  powershell -File tools/oceandrive/gate.ps1 approve'
        Write-Host 'Para desistir: powershell -File tools/oceandrive/gate.ps1 reject'
        exit 2
    }
    $base = (& git merge-base $mainSha $sha).Trim()
    Write-Host "Merge local criado em $branch (ainda NAO enviado)." -ForegroundColor Green
    Write-Host ''
    Write-Host 'Commits do upstream incluidos:'
    & git log --oneline --no-decorate "$base..$sha"
    Write-Host ''
    Write-Host 'Diff do merge (origin/main..HEAD):'
    & git diff --stat "$mainSha..HEAD"
    Write-Host ''
    Write-Host 'Revise o diff com: git diff origin/main..HEAD'
    Write-Host 'Se aprovar: powershell -File tools/oceandrive/gate.ps1 approve'
    Write-Host 'Se reprovar: powershell -File tools/oceandrive/gate.ps1 reject'
    exit 0
}

if ($Command -eq 'approve') {
    if (Test-Path '.git\MERGE_HEAD') { Fail 'Merge em andamento (conflitos pendentes). Resolva e faca commit antes de approve.' }
    $dirty = @(& git status --porcelain)
    if ($dirty.Count -gt 0) { Fail 'Working tree sujo. Faca commit ou stash antes de approve.' }
    $current = (& git rev-parse --abbrev-ref HEAD).Trim()
    $branches = Get-SyncBranches
    if ($current.StartsWith($SyncPrefix)) { $branch = $current }
    elseif ($branches.Count -eq 1) { $branch = $branches[0] }
    elseif ($branches.Count -eq 0) { Fail 'Nenhuma branch local de sync encontrada. Rode prepare primeiro.' }
    else { Fail "Voce nao esta na branch de sync e existem varias: $($branches -join ', '). Faca checkout da desejada." }
    & git fetch --no-tags origin main
    if ($LASTEXITCODE -ne 0) { Fail 'git fetch origin falhou.' }
    $mainSha = (& git rev-parse origin/main).Trim()
    & git merge-base --is-ancestor $mainSha $branch
    if ($LASTEXITCODE -ne 0) { Fail 'origin/main avancou depois do prepare. Rode reject e prepare de novo.' }
    $head = (& git rev-parse $branch).Trim()
    if ($head -eq $mainSha) { Fail "A branch $branch nao tem commits novos." }
    Write-Host "Enviando $branch para origin/main (dispara o workflow Release)..."
    & git push origin "${branch}:refs/heads/main"
    if ($LASTEXITCODE -ne 0) { Fail 'git push falhou.' }
    & git checkout main
    if ($LASTEXITCODE -eq 0) { & git pull --ff-only origin main }
    & git branch -D $branch
    Write-Host 'Aprovado e enviado para main.' -ForegroundColor Green
    Write-Host "Acompanhe: gh run list -R $ForkRepo --limit 5"
    Write-Host "Release:   https://github.com/$ForkRepo/releases/tag/braveheart"
    exit 0
}

if ($Command -eq 'reject') {
    if (Test-Path '.git\MERGE_HEAD') {
        & git merge --abort
    }
    $current = (& git rev-parse --abbrev-ref HEAD).Trim()
    if ($current.StartsWith($SyncPrefix)) {
        & git checkout main 2>$null
        if ($LASTEXITCODE -ne 0) { & git checkout --detach origin/main }
    }
    $branches = Get-SyncBranches
    foreach ($b in $branches) { & git branch -D $b }
    Write-Host 'Sync local descartado.' -ForegroundColor Green
    Write-Host 'Obs: se o gate do GitHub abriu um PR, feche-o no GitHub para reprovar tambem.'
    exit 0
}

if ($Command -eq 'status') {
    Write-Host 'Branches locais de sync:'
    $branches = Get-SyncBranches
    if ($branches.Count -eq 0) { Write-Host '  (nenhuma)' } else { $branches | ForEach-Object { Write-Host "  $_" } }
    if (Test-Path '.git\MERGE_HEAD') { Write-Host 'Merge em andamento (conflitos pendentes).' -ForegroundColor Yellow }
    Write-Host ''
    Write-Host 'PRs do gate no GitHub (label upstream-sync):'
    Show-GatePrs
    exit 0
}
