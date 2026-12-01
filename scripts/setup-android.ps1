param([switch]$Build)
$ErrorActionPreference = 'Stop'
$ProgressPreference = 'SilentlyContinue'
$project = Split-Path -Parent $PSScriptRoot
$toolDir = Join-Path $project '.tools'
New-Item -ItemType Directory -Force -Path $toolDir | Out-Null
function Download-Checked($url, $target, $checksum, $algorithm) {
    if (-not (Test-Path -LiteralPath $target)) {
        Write-Host "Downloading $(Split-Path -Leaf $target)"
        $client = New-Object System.Net.WebClient
        try { $client.DownloadFile($url, $target) } finally { $client.Dispose() }
    }
    if ((Get-FileHash -LiteralPath $target -Algorithm $algorithm).Hash.ToLowerInvariant() -ne $checksum.ToLowerInvariant()) {
        throw "Checksum mismatch for $target. Remove that archive and try again."
    }
}
$jdkDir = Join-Path $toolDir 'jdk'
if (-not (Test-Path -LiteralPath (Join-Path $jdkDir 'bin/java.exe'))) {
    $assets = Invoke-RestMethod 'https://api.adoptium.net/v3/assets/latest/17/hotspot?architecture=x64&image_type=jdk&os=windows&vendor=eclipse'
    $package = $assets[0].binary.package
    $archive = Join-Path $toolDir 'jdk.zip'
    Download-Checked $package.link $archive $package.checksum 'SHA256'
    Expand-Archive -LiteralPath $archive -DestinationPath (Join-Path $toolDir 'jdk-unpack') -Force
    $extracted = Get-ChildItem -LiteralPath (Join-Path $toolDir 'jdk-unpack') -Directory | Select-Object -First 1
    # Both paths are fixed descendants of this project's .tools directory.
    if (-not $extracted.FullName.StartsWith($toolDir + [IO.Path]::DirectorySeparatorChar)) { throw 'Unexpected JDK extraction path' }
    Move-Item -LiteralPath $extracted.FullName -Destination $jdkDir
}
$env:JAVA_HOME = $jdkDir
$env:PATH = "$jdkDir\bin;$env:PATH"
$sdkDir = Join-Path $toolDir 'android-sdk'
$env:ANDROID_HOME = $sdkDir
$env:GRADLE_USER_HOME = Join-Path $toolDir 'gradle-home'
$sdkManager = Join-Path $sdkDir 'cmdline-tools/19.0/bin/sdkmanager.bat'
if (-not (Test-Path -LiteralPath $sdkManager)) {
    [xml]$repository = (Invoke-WebRequest 'https://dl.google.com/android/repository/repository2-1.xml' -UseBasicParsing).Content
    $package = $repository.SelectSingleNode("//*[local-name()='remotePackage' and @path='cmdline-tools;19.0']")
    $archiveInfo = $package.SelectSingleNode(".//*[local-name()='archive'][*[local-name()='host-os']='windows']/*[local-name()='complete']")
    if ($null -eq $archiveInfo) { throw 'Could not locate official Windows Android SDK tools' }
    $url = $archiveInfo.SelectSingleNode("*[local-name()='url']").InnerText
    $checksum = $archiveInfo.SelectSingleNode("*[local-name()='checksum']").InnerText
    $archive = Join-Path $toolDir 'android-tools-19.zip'
    Download-Checked "https://dl.google.com/android/repository/$url" $archive $checksum 'SHA1'
    $unpack = Join-Path $toolDir 'android-unpack-19'
    Expand-Archive -LiteralPath $archive -DestinationPath $unpack -Force
    New-Item -ItemType Directory -Force -Path (Join-Path $sdkDir 'cmdline-tools') | Out-Null
    Move-Item -LiteralPath (Join-Path $unpack 'cmdline-tools') -Destination (Join-Path $sdkDir 'cmdline-tools/19.0')
}
# Running this setup accepts the Android SDK licenses displayed by sdkmanager.
1..20 | ForEach-Object { 'y' } | & $sdkManager "--sdk_root=$sdkDir" --licenses
if ($LASTEXITCODE -ne 0) { throw 'SDK license setup failed' }
& $sdkManager "--sdk_root=$sdkDir" 'platforms;android-35' 'build-tools;35.0.0' 'platform-tools'
if ($LASTEXITCODE -ne 0) { throw 'Android SDK installation failed' }
$gradleDir = Join-Path $toolDir 'gradle-8.11.1'
if (-not (Test-Path -LiteralPath (Join-Path $gradleDir 'bin/gradle.bat'))) {
    $checksum = (Invoke-RestMethod 'https://services.gradle.org/distributions/gradle-8.11.1-bin.zip.sha256').Trim()
    $archive = Join-Path $toolDir 'gradle.zip'
    Download-Checked 'https://services.gradle.org/distributions/gradle-8.11.1-bin.zip' $archive $checksum 'SHA256'
    Expand-Archive -LiteralPath $archive -DestinationPath $toolDir -Force
}
if ($Build) {
    Push-Location $project
    try {
        & (Join-Path $gradleDir 'bin/gradle.bat') --no-daemon :app:assembleDebug :app:lintDebug
        if ($LASTEXITCODE -ne 0) { throw 'Android build or lint failed' }
    } finally { Pop-Location }
}
Write-Host 'Android toolchain ready in .tools.'
