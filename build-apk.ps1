# Fork: builds My Mihon into MyMihon.apk next to this script, signed with the key the GitHub
# releases use, so it installs as an update over them. The first run finds that key, asks for its
# password and saves the signing setup in keystore.properties (gitignored) for later runs.
# Started by build-apk.cmd. Native tools write warnings to stderr, so errors are checked by exit code.

Set-Location $PSScriptRoot

$releaseKeySha256 = 'a109550830b217355874e0240ffa4fb90d313864efad97ab1d1508a3d068957f'
$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'
$keytool = Join-Path $env:JAVA_HOME 'bin\keytool.exe'
$propertiesFile = Join-Path $PSScriptRoot 'keystore.properties'

function Stop-WithError([string]$message) {
    Write-Host ''
    Write-Host $message -ForegroundColor Red
    exit 1
}

function ConvertTo-Fingerprint([string]$text) {
    ($text -replace '[^0-9A-Fa-f]', '').ToLower()
}

function Read-Password([string]$prompt) {
    $secure = Read-Host $prompt -AsSecureString
    $pointer = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
    try {
        [Runtime.InteropServices.Marshal]::PtrToStringBSTR($pointer)
    } finally {
        [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($pointer)
    }
}

function Find-KeyStores {
    $skipped = 'AppData', '.android', '.gradle', 'node_modules'
    $roots = @(
        Get-ChildItem $env:USERPROFILE -Directory -Force -ErrorAction SilentlyContinue |
            Where-Object { $skipped -notcontains $_.Name } |
            ForEach-Object { $_.FullName }
    )
    $roots += Get-PSDrive -PSProvider FileSystem |
        Where-Object { $_.Root -ne "$env:SystemDrive\" -and (Test-Path $_.Root) } |
        ForEach-Object { $_.Root }

    foreach ($root in $roots) {
        Get-ChildItem $root -Recurse -Depth 5 -File -Include *.jks, *.keystore, *.p12 -ErrorAction SilentlyContinue
    }
}

function Find-ReleaseAlias([string]$keyStore, [string]$password) {
    $listing = & $keytool -list -v -keystore $keyStore -storepass $password 2>&1
    if ($LASTEXITCODE -ne 0) { return $null }

    $alias = $null
    foreach ($line in $listing) {
        if ("$line" -match '^Alias name:\s*(.+)$') {
            $alias = $Matches[1].Trim()
        } elseif ("$line" -match '^\s*SHA256:\s*(\S+)' -and (ConvertTo-Fingerprint $Matches[1]) -eq $releaseKeySha256) {
            return $alias
        }
    }
    return $null
}

function Test-KeyPassword([string]$keyStore, [string]$storePassword, [string]$alias, [string]$keyPassword) {
    # Making a certificate request needs the private key, so it only succeeds with the right password.
    & $keytool -certreq -alias $alias -keystore $keyStore -storepass $storePassword -keypass $keyPassword *> $null
    return $LASTEXITCODE -eq 0
}

function New-SigningSetup {
    Write-Host 'First run: looking for your signing key (this can take a minute)...'
    $candidates = @(Find-KeyStores | Sort-Object FullName -Unique)
    if ($candidates.Count -eq 0) {
        $path = (Read-Host 'No key file found. Drag your .jks or .keystore file into this window and press Enter').Trim('"', ' ')
        if (-not (Test-Path $path)) { Stop-WithError "There's no file at $path." }
        $candidates = @(Get-Item $path)
    }
    Write-Host 'Key files found:'
    $candidates | ForEach-Object { Write-Host "  $($_.FullName)" }
    Write-Host ''

    for ($attempt = 1; $attempt -le 3; $attempt++) {
        $storePassword = Read-Password 'Password of your signing key'
        foreach ($candidate in $candidates) {
            $alias = Find-ReleaseAlias $candidate.FullName $storePassword
            if ($alias) {
                $keyStore = $candidate.FullName
                break
            }
        }
        if ($keyStore) { break }
        Write-Host "None of these files has the key your releases are signed with under that password. Try again." -ForegroundColor Yellow
    }
    if (-not $keyStore) { Stop-WithError 'Could not open your release key. Nothing was built.' }
    Write-Host "Found your release key in $keyStore (alias $alias)."

    $keyPassword = $storePassword
    if (-not (Test-KeyPassword $keyStore $storePassword $alias $keyPassword)) {
        $keyPassword = Read-Password "The key '$alias' has its own password. Enter it"
        if (-not (Test-KeyPassword $keyStore $storePassword $alias $keyPassword)) {
            Stop-WithError 'That key password is wrong. Nothing was built.'
        }
    }

    # .properties files treat backslashes as escapes.
    $lines = @(
        "storeFile=$($keyStore -replace '\\', '/')"
        "storePassword=$($storePassword -replace '\\', '\\')"
        "keyAlias=$($alias -replace '\\', '\\')"
        "keyPassword=$($keyPassword -replace '\\', '\\')"
    )
    Set-Content -Path $propertiesFile -Value $lines -Encoding ASCII
    Write-Host 'Saved the signing setup in keystore.properties; later runs skip these questions.'
    Write-Host ''
}

if (-not (Test-Path $propertiesFile)) { New-SigningSetup }

Write-Host 'Building My Mihon (takes a few minutes)...'
& .\gradlew.bat :app:assembleRelease --console=plain
if ($LASTEXITCODE -ne 0) {
    Stop-WithError 'The build failed. If it is about signing, delete keystore.properties and run this again.'
}

$buildTools = Get-ChildItem "$env:LOCALAPPDATA\Android\Sdk\build-tools" -Directory |
    Sort-Object { [version]($_.Name -replace '[^0-9.].*$', '') } |
    Select-Object -Last 1
$apksigner = Join-Path $buildTools.FullName 'apksigner.bat'
$builtApk = Join-Path $PSScriptRoot 'app\build\outputs\apk\release\app-universal-release.apk'

$signer = & $apksigner verify --print-certs $builtApk 2>&1 |
    Where-Object { "$_" -match 'certificate SHA-256 digest:\s*(\S+)' } |
    ForEach-Object { ConvertTo-Fingerprint $Matches[1] } |
    Select-Object -First 1
if ($signer -ne $releaseKeySha256) {
    Stop-WithError "The APK isn't signed with your release key, so it couldn't update the app. Delete keystore.properties and run this again."
}

$output = Join-Path $PSScriptRoot 'MyMihon.apk'
Copy-Item $builtApk $output -Force
Write-Host ''
Write-Host "Done: $output" -ForegroundColor Green
Write-Host 'It is signed with your release key and installs as an update over My Mihon.'
