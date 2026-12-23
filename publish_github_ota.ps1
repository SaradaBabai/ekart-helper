param(
    [string]$Notes = "Latest Ekart Fast Helper update (OTA enabled)"
)

$ErrorActionPreference = "Stop"

$projDir = $PSScriptRoot
$manifestPath = "$projDir\app\src\main\AndroidManifest.xml"
$apkPath = "$projDir\apk\EkartFastHelper.apk"
$repoUrl = "https://github.com/SaradaBabai/ekart-helper.git"
$rawBase = "https://raw.githubusercontent.com/SaradaBabai/ekart-helper"

if (-not (Test-Path $apkPath)) {
    throw "APK not found at $apkPath. Run .\build_apk.ps1 first."
}

[xml]$manifest = Get-Content $manifestPath
$ns = "http://schemas.android.com/apk/res/android"
$vCode = [int]$manifest.manifest.GetAttribute("versionCode", $ns)
$vName = $manifest.manifest.GetAttribute("versionName", $ns)

Copy-Item -Force $apkPath "$projDir\EkartFastHelper.apk"

$tagRef = "v$vName"
$manifestJson = @{
    versionCode = $vCode
    versionName = $vName
    apkUrl = "$rawBase/$tagRef/EkartFastHelper.apk"
    notes = $Notes
} | ConvertTo-Json
[System.IO.File]::WriteAllText("$projDir\update.json", $manifestJson, [System.Text.UTF8Encoding]::new($false))

$readmePath = "$projDir\README.md"
if (Test-Path $readmePath) {
    $readmeContent = Get-Content -Raw -Encoding UTF8 $readmePath
    $readmeContent = [regex]::Replace($readmeContent, '\*\*v[0-9.]+\*\* \(Build \d+\)', "**v$vName** (Build $vCode)")
    $readmeContent = [regex]::Replace($readmeContent, 'EkartFastHelper\.apk \(v[0-9.]+\)', "EkartFastHelper.apk (v$vName)")
    $readmeContent = [regex]::Replace($readmeContent, 'https://raw\.githubusercontent\.com/SaradaBabai/ekart-helper/v[0-9.]+/EkartFastHelper\.apk', "$rawBase/$tagRef/EkartFastHelper.apk")
    [System.IO.File]::WriteAllText($readmePath, $readmeContent, [System.Text.UTF8Encoding]::new($false))
}

Set-Location $projDir
if (-not (Test-Path "$projDir\.git")) {
    git init -b main
    git remote add origin $repoUrl
}
if (-not (git config user.name)) { git config user.name "SaradaBabai" }
if (-not (git config user.email)) { git config user.email "saradababai@users.noreply.github.com" }

git add -A
$status = git status --porcelain
if ($status) {
    git commit -m "Release v$vName (Build $vCode)"
}
git tag -f $tagRef

Write-Host "Pushing v$vName (Build $vCode) + tag $tagRef to $repoUrl..."
git -c credential.interactive=never push -u origin main --tags -f
