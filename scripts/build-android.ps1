param([switch]$Offline, [string]$ServerUrl)
$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$toolDir = Join-Path $project '.tools'
$env:JAVA_HOME = Join-Path $toolDir 'jdk'
$env:ANDROID_HOME = Join-Path $toolDir 'android-sdk'
$env:GRADLE_USER_HOME = Join-Path $toolDir 'gradle-home'
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
$gradle = Join-Path $toolDir 'gradle-8.11.1/bin/gradle.bat'
if (-not (Test-Path -LiteralPath $gradle)) { throw 'Run scripts/setup-android.ps1 first, or build with Android Studio.' }
Push-Location $project
try {
    $gradleArgs = @('--no-daemon')
    if ($Offline) { $gradleArgs += '--offline' }
    if ($ServerUrl) { $gradleArgs += "-PfamilyServerUrl=$ServerUrl" }
    if (-not (Test-Path -LiteralPath (Join-Path $project 'gradlew.bat'))) {
        $checksum = (Get-FileHash -LiteralPath (Join-Path $toolDir 'gradle.zip') -Algorithm SHA256).Hash.ToLowerInvariant()
        & $gradle @gradleArgs wrapper --gradle-version 8.11.1 --distribution-type bin --gradle-distribution-sha256-sum $checksum
        if ($LASTEXITCODE -ne 0) { throw 'Gradle wrapper generation failed' }
    }
    & $gradle @gradleArgs :app:assembleDebug :app:lintDebug
    if ($LASTEXITCODE -ne 0) { throw 'Android build or lint failed' }
} finally { Pop-Location }
