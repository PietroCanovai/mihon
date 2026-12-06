# Fork: builds My Mihon into MyMihon.apk next to this script. Releases are signed with this computer's
# debug key (~/.android/debug.keystore), the key the installed apps have, so the APK installs as an
# update; an APK signed with any other key is refused, since Android would reject it as a conflict.
# Started by build-apk.cmd. Native tools write warnings to stderr, so errors are checked by exit code.

Set-Location $PSScriptRoot

$releaseKeySha256 = '48849a4cde0289d8973e4569aad3977e2746a3c9c3b8da0ed42947e675499977'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'

function Stop-WithError([string]$message) {
    Write-Host ''
    Write-Host $message -ForegroundColor Red
    exit 1
}

Write-Host 'Building My Mihon (takes a few minutes)...'
# Local builds leave the updater off unless asked; these are the builds it updates.
& .\gradlew.bat :app:assembleRelease -Penable-updater --console=plain
if ($LASTEXITCODE -ne 0) { Stop-WithError 'The build failed.' }

$buildTools = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools" -Directory |
    Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } |
    Select-Object -Last 1
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$builtApk = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-universal-release.apk'

$signer = & $apksigner verify --print-certs $builtApk 2>&1 |
    Where-Object { "$_" -match 'certificate SHA-256 digest:\s*(\S+)' } |
    ForEach-Object { ($Matches[1] -replace '[^0-9A-Fa-f]', '').ToLower() } |
    Select-Object -First 1
if ($signer -ne $releaseKeySha256) {
    Stop-WithError ("The APK isn't signed with this computer's usual key, so it couldn't update the app. " +
        'If keystore.properties exists, delete it and run this again.')
}

$output = Join-Path $PSScriptRoot 'MyMihon.apk'
Copy-Item $builtApk $output -Force
Write-Host ''
Write-Host "Done: $output" -ForegroundColor Green
Write-Host 'It installs as an update over My Mihon.'
