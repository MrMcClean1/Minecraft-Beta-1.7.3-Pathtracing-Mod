# Publishes the release files from release\<version> (made by release.py) to GitHub, and sets each repo's
# description and topics. Needs the GitHub CLI, signed in:  winget install GitHub.cli  then  gh auth login
# Push both repos and their v<version> tags first. Running it again updates the releases (files are replaced).
#   powershell -ExecutionPolicy Bypass -File publish-github.ps1 [-Version 0.9.0]
param([string]$Version = "0.9.0")
$ErrorActionPreference = "Stop"
$rel = Resolve-Path (Join-Path $PSScriptRoot "..\..\..\release\$Version")
if (-not (Get-Command gh -ErrorAction SilentlyContinue)) { throw "Install the GitHub CLI first: winget install GitHub.cli, then gh auth login" }
$mod  = "MrMcClean1/Minecraft-Beta-1.7.3-Pathtracing-Mod"
$pack = "MrMcClean1/Minecraft-Beta-1.7.3-Pathtraced-Industrial-Exploration-Modpack"

function Publish($repo, $title, $notesFile, $files) {
    # GitHub shows the title above the notes, so the notes' own first line (# title) is left out
    $notes = Join-Path $env:TEMP "betapt-notes.md"
    Get-Content -Encoding UTF8 (Join-Path $rel $notesFile) | Select-Object -Skip 1 | Set-Content -Encoding UTF8 $notes
    $paths = $files | ForEach-Object { Join-Path $rel $_ }
    foreach ($p in $paths) { if (-not (Test-Path $p)) { throw "Missing $p (run release.py first)" } }
    gh release view "v$Version" --repo $repo *> $null
    if ($LASTEXITCODE -eq 0) {
        Write-Host "Updating release v$Version of $repo"
        gh release edit "v$Version" --repo $repo --title $title --notes-file $notes
        gh release upload "v$Version" --repo $repo --clobber @paths
    } else {
        Write-Host "Creating release v$Version of $repo"
        gh release create "v$Version" --repo $repo --title $title --notes-file $notes --verify-tag --latest @paths
    }
    if ($LASTEXITCODE -ne 0) { throw "gh failed for $repo (is the v$Version tag pushed?)" }
}

Publish $mod  "Beta Path Tracer $Version" "NOTES-mod.md"     @("betapt-$Version.jar", "BetaPT.zip")
Publish $pack "Beta PT Modpack $Version"  "NOTES-modpack.md" @("BetaPT-Modpack.zip", "BetaPT-Modpack-Server.tar.gz")

gh repo edit $mod --description "Real-time path tracing for Minecraft Beta 1.7.3 (Babric): Vulkan ray tracing with an OpenGL fallback, real sun, sky and torch light, reflections, FSR 3.1." `
    --homepage "https://github.com/$mod/releases/latest" `
    --add-topic minecraft --add-topic minecraft-mod --add-topic path-tracing --add-topic ray-tracing --add-topic vulkan `
    --add-topic opengl --add-topic babric --add-topic beta-1-7-3 --add-topic fabric-mod
gh repo edit $pack --description "Minecraft Beta 1.7.3 modpack with real-time path tracing: IndustrialCraft 2, BuildCraft, RedPower, Equivalent Exchange, The Aether, Twilight Forest. One-link install in Prism Launcher." `
    --homepage "https://github.com/$pack/releases/latest" `
    --add-topic minecraft --add-topic modpack --add-topic minecraft-modpack --add-topic path-tracing --add-topic babric `
    --add-topic beta-1-7-3 --add-topic stationapi --add-topic industrialcraft --add-topic prism-launcher
Write-Host "Done:"
Write-Host "  https://github.com/$mod/releases/tag/v$Version"
Write-Host "  https://github.com/$pack/releases/tag/v$Version"
