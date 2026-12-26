$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$deps = (New-Item -ItemType Directory -Force -Path '.build-tools/deps').FullName
function Get-Dependency([string]$Url, [string]$Name, [string]$Hash) {
    $path = Join-Path $deps $Name
    if (-not (Test-Path -LiteralPath $path) -or (Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $Hash) {
        & curl.exe --fail --location --retry 2 --max-time 90 --silent --show-error $Url --output $path
        if ($LASTEXITCODE -ne 0) { throw "Download failed: $Name" }
    }
    if ((Get-FileHash -LiteralPath $path -Algorithm SHA256).Hash -ne $Hash) { throw "Checksum mismatch: $Name" }
    return $path
}
$net = Get-Dependency 'https://api.nuget.org/v3-flatcontainer/zxing.net/0.16.11/zxing.net.0.16.11.nupkg' 'zxing.net.zip' '7D39234D668E558B3D374D18116ED57021D7C0DF482801F1E1DB4F1DB9314EC3'
Expand-Archive -LiteralPath $net -DestinationPath (Join-Path $deps 'zxing.net') -Force
$null = Get-Dependency 'https://repo.maven.apache.org/maven2/com/google/zxing/core/3.5.3/core-3.5.3.jar' 'zxing-core.jar' '8D8064C1636FDAEF7189DD9055C7D59950A8940A12F2293956446EC3C109FD82'
$pairing = Get-Dependency 'https://api.nuget.org/v3-flatcontainer/bouncycastle.cryptography/2.6.2/bouncycastle.cryptography.2.6.2.nupkg' 'bouncy-csharp.zip' '623936FB1FD171579C706390390711282898CF2C759A5167852E5AB82208F8CB'
Expand-Archive -LiteralPath $pairing -DestinationPath (Join-Path $deps 'bouncy-csharp') -Force
$null = Get-Dependency 'https://repo.maven.apache.org/maven2/org/bouncycastle/bcprov-jdk15to18/1.87/bcprov-jdk15to18-1.87.jar' 'bouncy-java.jar' '0F1AE1E90ADBDF1804F53C5BD3B5E43085AE367C0BD82F1035911A810D9E796D'
