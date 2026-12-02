param(
    [string]$ApkPath = 'app/build/outputs/apk/debug/app-debug.apk',
    [string]$NotesFile,
    [string]$Repository = 'saikumarnukala/family_guard'
)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$project = Split-Path -Parent $PSScriptRoot
$toolDir = Join-Path $project '.tools'
if ($Repository -ne 'saikumarnukala/family_guard') { throw 'The app updater only trusts saikumarnukala/family_guard releases.' }
if (-not [IO.Path]::IsPathRooted($ApkPath)) { $ApkPath = Join-Path $project $ApkPath }
$ApkPath = (Resolve-Path -LiteralPath $ApkPath).Path
$env:JAVA_HOME = Join-Path $toolDir 'jdk'
$aapt = Join-Path $toolDir 'android-sdk/build-tools/35.0.0/aapt.exe'
$apksigner = Join-Path $toolDir 'android-sdk/build-tools/35.0.0/apksigner.bat'
& $apksigner verify $ApkPath
if ($LASTEXITCODE -ne 0) { throw 'APK signature verification failed' }
$badging = & $aapt dump badging $ApkPath
if ($LASTEXITCODE -ne 0) { throw 'Could not inspect APK metadata' }
$packageLine = $badging | Where-Object { $_ -like 'package:*' } | Select-Object -First 1
if ($packageLine -notmatch "name='family.guard' versionCode='([0-9]+)' versionName='([0-9]+\.[0-9]+\.[0-9]+)'") { throw 'Unexpected APK package or version' }
$versionCode = [long]$Matches[1]
$versionName = $Matches[2]
$sdkLine = $badging | Where-Object { $_ -like 'sdkVersion:*' } | Select-Object -First 1
if ($sdkLine -notmatch "sdkVersion:'([0-9]+)'") { throw 'Missing APK minimum SDK version' }
$minSdk = [int]$Matches[1]
$tag = "v$versionName"
$notes = if ($NotesFile) { Get-Content -LiteralPath $NotesFile -Raw -Encoding UTF8 } else { "FamilyGuard $versionName update." }
$notes = $notes.Trim()
if ($notes.Length -gt 6000) { throw 'Keep release notes under 6000 characters' }
$releaseDir = Join-Path $toolDir "releases/$tag"
New-Item -ItemType Directory -Force -Path $releaseDir | Out-Null
$manifestPath = Join-Path $releaseDir 'update.json'
$manifest = [ordered]@{
    schemaVersion = 1
    applicationId = 'family.guard'
    versionCode = $versionCode
    versionName = $versionName
    minSdk = $minSdk
    assetName = 'familyguard.apk'
    size = (Get-Item -LiteralPath $ApkPath).Length
    sha256 = (Get-FileHash -LiteralPath $ApkPath -Algorithm SHA256).Hash.ToLowerInvariant()
    notes = $notes
}
[IO.File]::WriteAllText($manifestPath, ($manifest | ConvertTo-Json), (New-Object Text.UTF8Encoding($false)))

# Credentials stay in memory. Never print git credential-helper output or API headers.
$apiToken = $env:GH_TOKEN
if (-not $apiToken) { $apiToken = $env:GITHUB_TOKEN }
if (-not $apiToken) {
    $credential = "protocol=https`nhost=github.com`n`n" | git -C $project credential fill
    if ($LASTEXITCODE -ne 0) { throw 'GitHub authentication is required. Sign in to Git or set GH_TOKEN in this shell.' }
    foreach ($line in $credential) { if ($line.StartsWith('password=')) { $apiToken = $line.Substring(9) } }
    $credential = $null
}
if (-not $apiToken) { throw 'No GitHub credential is available' }
$headers = @{ Authorization = "Bearer $apiToken"; Accept = 'application/vnd.github+json'; 'X-GitHub-Api-Version' = '2022-11-28'; 'User-Agent' = 'FamilyGuard-Publisher' }
$base = "https://api.github.com/repos/$Repository"
try {
    $existing = $null
    try { $existing = Invoke-RestMethod -Uri "$base/releases/tags/$tag" -Headers $headers }
    catch { if ([int]$_.Exception.Response.StatusCode -ne 404) { throw } }
    if ($existing) { throw "A release already exists for $tag. Increase the Android version before publishing another update." }
    $commit = (git -C $project rev-parse HEAD).Trim()
    if ($LASTEXITCODE -ne 0) { throw 'Commit and push the update source before publishing' }
    $body = @{ tag_name = $tag; target_commitish = $commit; name = "FamilyGuard $versionName"; body = $notes; draft = $true; prerelease = $false } | ConvertTo-Json
    $release = Invoke-RestMethod -Uri "$base/releases" -Method Post -Headers $headers -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($body))
    $upload = $release.upload_url.Split('{')[0]
    # Upload into a draft; make the release discoverable only after both assets exist.
    Invoke-RestMethod -Uri "${upload}?name=familyguard.apk" -Method Post -Headers $headers -ContentType 'application/vnd.android.package-archive' -InFile $ApkPath | Out-Null
    Invoke-RestMethod -Uri "${upload}?name=update.json" -Method Post -Headers $headers -ContentType 'application/json' -InFile $manifestPath | Out-Null
    $published = Invoke-RestMethod -Uri "$base/releases/$($release.id)" -Method Patch -Headers $headers -ContentType 'application/json' -Body '{"draft":false,"make_latest":"true"}'
    Write-Host "Published $($published.html_url)"
} finally {
    $apiToken = $null
    $headers = $null
}
