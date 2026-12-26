$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { (Get-ChildItem -LiteralPath '../.build-tools/jdk' -Directory | Select-Object -First 1).FullName }
$java = Join-Path $jdk 'bin/java.exe'; $javac = Join-Path $jdk 'bin/javac.exe'
$csc = Join-Path $env:WINDIR 'Microsoft.NET/Framework64/v4.0.30319/csc.exe'
$scratchRoot = [IO.Path]::GetFullPath((Join-Path (Split-Path -Parent $PSScriptRoot) '.build'))
$run = (New-Item -ItemType Directory -Force -Path (Join-Path $scratchRoot ('test-' + [Guid]::NewGuid().ToString('N')))).FullName
try {
    $hostIp = [Net.NetworkInformation.NetworkInterface]::GetAllNetworkInterfaces() | Where-Object { $_.OperationalStatus -eq 'Up' } | ForEach-Object { $_.GetIPProperties().UnicastAddresses } | ForEach-Object Address | Where-Object { $_.AddressFamily -eq 'InterNetwork' -and -not [Net.IPAddress]::IsLoopback($_) -and -not $_.ToString().StartsWith('169.254.') } | Select-Object -First 1
    if (-not $hostIp) { throw 'An active IPv4 interface is required for the test.' }
    $fixture = "$run/Fixture.exe"
    $pairing = (Resolve-Path -LiteralPath '../.build-tools/deps/bouncy-csharp/lib/net461/BouncyCastle.Cryptography.dll').Path
    Copy-Item -LiteralPath $pairing -Destination $run
    $pairingJar = (Resolve-Path -LiteralPath '../.build-tools/deps/bouncy-java.jar').Path
    $classpath = "$run;$pairingJar"
    & $csc /nologo /target:exe "/out:$fixture" "/r:$pairing" (Resolve-Path 'Fixture.cs').Path (Resolve-Path '../windows/TransferServer.cs').Path (Resolve-Path '../windows/TransferClient.cs').Path (Resolve-Path '../windows/ShortPairing.cs').Path
    if ($LASTEXITCODE -ne 0) { throw 'C# compilation failed' }
    $src = '../android/src/cn/wangdu/transfer'
    & $javac --release 8 -encoding UTF-8 -classpath $pairingJar -d $run (Resolve-Path 'Interop.java').Path (Resolve-Path 'HostFixture.java').Path (Resolve-Path "$src/Peer.java").Path (Resolve-Path "$src/Host.java").Path (Resolve-Path "$src/InboxStorage.java").Path (Resolve-Path "$src/AndroidIdentity.java").Path (Resolve-Path "$src/ShortPairing.java").Path
    if ($LASTEXITCODE -ne 0) { throw 'Java compilation failed' }
    foreach ($mode in @('pin','link','future-tls')) {
        foreach ($server in @('Windows','Java')) {
            foreach ($client in @('Windows','Java')) {
                if ($mode -eq 'future-tls' -and ($server -ne 'Java' -or $client -ne 'Windows')) { continue }
                Write-Host "$client client -> $server server ($mode)"
                $case = (New-Item -ItemType Directory -Path "$run/$client-to-$server-$mode").FullName
                $program = if ($server -eq 'Windows') { $fixture } else { $java }
                $params = if ($server -eq 'Windows') { '"{0}" {1}' -f $case,$hostIp } else { '-cp "{0}" cn.wangdu.transfer.HostFixture "{1}" {2}' -f $classpath,$case,$hostIp }
                if ($mode -eq 'future-tls') { $params += ' future' }
                $process = Start-Process -FilePath $program -ArgumentList $params -WindowStyle Hidden -RedirectStandardError "$case/server-error.log" -PassThru
                try {
                    for ($i = 0; $i -lt 120 -and -not (Test-Path -LiteralPath "$case/invite"); $i++) {
                        if ($process.HasExited) { break }; Start-Sleep -Milliseconds 100
                    }
                    if (-not (Test-Path -LiteralPath "$case/invite")) {
                        $log = Get-Content -LiteralPath "$case/server-error.log" -Raw; throw "Fixture did not start: $log"
                    }
                    if ($mode -eq 'link') { New-Item -ItemType File -Path "$case/use-link" | Out-Null }
                    if ($mode -eq 'future-tls') { & $fixture $case --future-tls }
                    elseif ($client -eq 'Windows') { & $fixture $case --join }
                    else {
                        # Exercise the Android host with a client that cannot negotiate the old AES-128-only configuration.
                        $tlsOptions = @(if ($server -eq 'Java' -and $mode -eq 'pin') { '-Djdk.tls.client.cipherSuites=TLS_ECDHE_RSA_WITH_AES_256_GCM_SHA384' })
                        & $java @tlsOptions -cp $classpath cn.wangdu.transfer.Interop $case
                    }
                    if ($LASTEXITCODE -ne 0) { throw "Integration tests failed: $client client -> $server server" }
                } finally {
                    New-Item -ItemType File -Force -Path "$case/done" | Out-Null
                    if (-not $process.WaitForExit(3000)) { $process.Kill() }
                }
            }
        }
    }
} finally {
    $scratch = Get-Item -LiteralPath $run -ErrorAction SilentlyContinue
    if ($scratch -and $scratch.PSIsContainer -and $scratch.Parent.FullName -eq $scratchRoot -and
        $scratch.Name -match '^test-[0-9a-f]{32}$' -and -not ($scratch.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
        Remove-Item -LiteralPath $scratch.FullName -Recurse -Force
    }
}
