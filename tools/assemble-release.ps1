# Run in an interactive PowerShell terminal. Never pass passwords as arguments.
$ErrorActionPreference = 'Stop'
$root = Split-Path $PSScriptRoot -Parent
if (-not (Test-Path -LiteralPath (Join-Path $root 'keystore.properties') -PathType Leaf)) {
    throw 'Missing keystore.properties. See README.md.'
}
if ([Console]::IsInputRedirected) { throw 'Use an interactive terminal.' }

Push-Location $root
try {
    $store = Read-Host 'JKS password' -AsSecureString
    if (!$store.Length) { throw 'A keystore password is required.' }
    $key = Read-Host 'Key password (Enter if identical)' -AsSecureString
    $env:PC_RELEASE_STORE_PASSWORD = [PSCredential]::new('store', $store).GetNetworkCredential().Password
    $env:PC_RELEASE_KEY_PASSWORD = if ($key.Length) {
        [PSCredential]::new('key', $key).GetNetworkCredential().Password
    } else {
        $env:PC_RELEASE_STORE_PASSWORD
    }
    & .\gradlew.bat --offline --no-daemon --no-configuration-cache --console=plain :app:assembleRelease
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' }
} finally {
    $env:PC_RELEASE_STORE_PASSWORD = $null
    $env:PC_RELEASE_KEY_PASSWORD = $null
    if ($store) { $store.Dispose() }
    if ($key) { $key.Dispose() }
    Pop-Location
}
