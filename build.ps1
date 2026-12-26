param([ValidateSet('all','windows','android')][string]$Target = 'all')
$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
function Invoke-BuildTool([string]$Tool, [string[]]$Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw ("{0} exited with code {1}" -f $Tool, $LASTEXITCODE) }
}
$root = $PSScriptRoot
$out = (New-Item -ItemType Directory -Force -Path (Join-Path $root 'dist')).FullName
$noticeNames = @('LICENSE', 'THIRD-PARTY-NOTICES.txt')
$noticePaths = @($noticeNames | ForEach-Object { (Resolve-Path -LiteralPath $_).Path })
Copy-Item -LiteralPath $noticePaths -Destination $out
if ($Target -ne 'android') {
    $csc = Join-Path $env:WINDIR 'Microsoft.NET\Framework64\v4.0.30319\csc.exe'
    $dep = (Resolve-Path -LiteralPath '.build-tools/deps/zxing.net/lib/net48/zxing.dll').Path
    $source = @(Get-ChildItem -LiteralPath windows -Filter '*.cs' -File | ForEach-Object FullName)
    $noticeResources = @($noticePaths | ForEach-Object { "/resource:$_,$([IO.Path]::GetFileName($_))" })
    $pairing = (Resolve-Path -LiteralPath '.build-tools/deps/bouncy-csharp/lib/net461/BouncyCastle.Cryptography.dll').Path
    $icon = (Resolve-Path -LiteralPath 'windows/wangdu.ico').Path
    $brand = (Resolve-Path -LiteralPath 'windows/wangdu-brand.png').Path
    Invoke-BuildTool $csc (@('/nologo','/target:winexe','/optimize+',"/out:$out\Wangdu.exe","/win32icon:$icon","/resource:$brand,Wangdu.Brand.png",'/r:System.Core.dll','/r:System.Windows.Forms.dll','/r:System.Drawing.dll',"/r:$dep","/resource:$dep,Wangdu.zxing.dll","/r:$pairing","/resource:$pairing,Wangdu.BouncyCastle.Cryptography.dll") + $noticeResources + $source)
}
if ($Target -ne 'windows') {
    $jdk = if ($env:JAVA_HOME) { $env:JAVA_HOME } else { (Get-ChildItem -LiteralPath '.build-tools/jdk' -Directory | Select-Object -First 1).FullName }
    $sdk = if ($env:ANDROID_SDK_ROOT) { $env:ANDROID_SDK_ROOT } elseif ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { (Resolve-Path -LiteralPath '.build-tools/sdk').Path }
    $tools = Join-Path $sdk 'build-tools/35.0.0'
    if (-not (Test-Path -LiteralPath $tools)) { $tools = Join-Path $sdk 'build-tools/android-15' }
    $platform = Join-Path $sdk 'platforms/android-35/android.jar'
    function Native-Path([string]$Path) {
        $absolute = [IO.Path]::GetFullPath($Path); $base = $root.TrimEnd('\') + '\'
        if ($absolute.StartsWith($base, [StringComparison]::OrdinalIgnoreCase)) { return $absolute.Substring($base.Length) }
        return $absolute
    }
    $java = Join-Path $jdk 'bin/java.exe'; $javac = Join-Path $jdk 'bin/javac.exe'; $keytool = Join-Path $jdk 'bin/keytool.exe'
    $dep = (Resolve-Path -LiteralPath '.build-tools/deps/zxing-core.jar').Path
    $pairing = (Resolve-Path -LiteralPath '.build-tools/deps/bouncy-java.jar').Path
    $scratchRoot = [IO.Path]::GetFullPath((Join-Path $root '.build'))
    $build = (New-Item -ItemType Directory -Force -Path (Join-Path $scratchRoot ('android-' + [Guid]::NewGuid().ToString('N')))).FullName
    try {
        $classes = (New-Item -ItemType Directory -Path "$build/classes").FullName
        $dex = (New-Item -ItemType Directory -Path "$build/dex").FullName
        $manifest = (Resolve-Path -LiteralPath 'android/AndroidManifest.xml').Path
        $resources = (Resolve-Path -LiteralPath 'android/res').Path
        $source = @(Get-ChildItem -LiteralPath 'android/src' -Recurse -Filter '*.java' -File | ForEach-Object FullName)
        Invoke-BuildTool (Join-Path $tools 'aapt2.exe') @('compile','--dir',(Native-Path $resources),'-o',(Native-Path "$build/resources.zip"))
        Invoke-BuildTool (Join-Path $tools 'aapt2.exe') @('link','-I',(Native-Path $platform),'--manifest',(Native-Path $manifest),'-o',(Native-Path "$build/unsigned.apk"),'-R',(Native-Path "$build/resources.zip"),'--auto-add-overlay')
        Invoke-BuildTool $javac (@('--release','8','-encoding','UTF-8','-classpath',"$platform;$dep;$pairing",'-d',$classes) + $source)
        $compiled = @(Get-ChildItem -LiteralPath $classes -Recurse -Filter '*.class' -File | ForEach-Object FullName)
        Invoke-BuildTool $java (@('-cp',(Join-Path $tools 'lib/d8.jar'),'com.android.tools.r8.D8','--min-api','23','--lib',$platform,'--output',$dex,$dep,$pairing) + $compiled)
        Add-Type -AssemblyName System.IO.Compression
        Add-Type -AssemblyName System.IO.Compression.FileSystem
        $apk = [IO.Compression.ZipFile]::Open("$build/unsigned.apk", [IO.Compression.ZipArchiveMode]::Update)
        try {
            Get-ChildItem -LiteralPath $dex -Filter 'classes*.dex' | ForEach-Object { [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk,$_.FullName,$_.Name) | Out-Null }
            foreach ($notice in $noticePaths) {
                $entry = 'assets/' + [IO.Path]::GetFileName($notice)
                [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($apk, $notice, $entry) | Out-Null
            }
        } finally { $apk.Dispose() }
        Invoke-BuildTool (Join-Path $tools 'zipalign.exe') @('-f','4',(Native-Path "$build/unsigned.apk"),(Native-Path "$build/aligned.apk"))
        $key = Join-Path $root '.build-tools/wangdu-dev.p12'; $pass = Join-Path $root '.build-tools/wangdu-dev.pass'
        $hasKey = Test-Path -LiteralPath $key -PathType Leaf
        $hasPass = Test-Path -LiteralPath $pass -PathType Leaf
        if ($hasKey -ne $hasPass) { throw 'APK signing requires both wangdu-dev.p12 and wangdu-dev.pass. Restore the missing file before building.' }
        if (-not $hasKey) {
            $secret = [Guid]::NewGuid().ToString('N') + [Guid]::NewGuid().ToString('N')
            [IO.File]::WriteAllText($pass, $secret)
            Invoke-BuildTool $keytool @('-genkeypair','-storetype','PKCS12','-keystore',$key,'-storepass:file',$pass,'-alias','wangdu','-keyalg','RSA','-keysize','2048','-validity','3650','-dname','CN=Wangdu')
        }
        $signer = Join-Path $tools 'lib/apksigner.jar'
        Invoke-BuildTool $java @('-jar',$signer,'sign','--v4-signing-enabled','false','--ks',$key,'--ks-key-alias','wangdu','--ks-pass',"file:$pass",'--out',"$out/Wangdu.apk","$build/aligned.apk")
        Invoke-BuildTool $java @('-jar',$signer,'verify','--verbose',"$out/Wangdu.apk")
    } finally {
        $scratch = Get-Item -LiteralPath $build -ErrorAction SilentlyContinue
        if ($scratch -and $scratch.PSIsContainer -and $scratch.Parent.FullName -eq $scratchRoot -and
            $scratch.Name -match '^android-[0-9a-f]{32}$' -and -not ($scratch.Attributes -band [IO.FileAttributes]::ReparsePoint)) {
            Remove-Item -LiteralPath $scratch.FullName -Recurse -Force
        }
    }
}
