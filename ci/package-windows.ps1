$ErrorActionPreference = 'Stop'

function Assert-Exit($step) {
    if ($LASTEXITCODE -ne 0) { throw "$step failed with exit code $LASTEXITCODE" }
}

switch ("$env:GITHUB_EVENT_NAME/$env:GITHUB_REF") {
    'push/refs/heads/release/2.2' {
        if ($env:MODORBIT_PERSONAL_INPUT -cne 'false') { throw 'The review branch requires disposable fixtures.' }
    }
    'push/refs/heads/release/2.2-personal' {
        if ($env:MODORBIT_PERSONAL_INPUT -cne 'true') { throw 'The personal branch requires the exact reviewed Desktop defaults.' }
    }
    { $_ -like 'workflow_dispatch/*' } {
        if ($env:MODORBIT_PERSONAL_INPUT -cnotin @('true', 'false')) { throw 'Manual builds require prepared defaults.' }
    }
    default { throw 'This event and ref cannot build Windows artifacts.' }
}

if (-not $env:JAVA_HOME_25_X64) { throw 'Use a Windows runner with an installed x64 JDK 25.' }
$env:JAVA_HOME = $env:JAVA_HOME_25_X64
$java = Join-Path $env:JAVA_HOME 'bin\java.exe'
if (-not (Test-Path -LiteralPath $java)) { throw 'The runner JDK 25 path is missing java.exe.' }
$env:MODORBIT_DEFAULTS_DIR = (Resolve-Path -LiteralPath 'work/defaults').Path
$scratch = (New-Item -Path "work\windows-ci-$env:GITHUB_RUN_ID-$env:GITHUB_RUN_ATTEMPT" -ItemType Directory).FullName
$native = Join-Path $scratch 'native'
$testRoaming = (New-Item -Path (Join-Path $scratch 'roaming') -ItemType Directory).FullName
$ntfsTemp = Join-Path $env:LOCALAPPDATA "Temp\ModOrbit-CI-$env:GITHUB_RUN_ID-$env:GITHUB_RUN_ATTEMPT"
$testTemp = (New-Item -Path $ntfsTemp -ItemType Directory).FullName
if ([IO.DriveInfo]::new([IO.Path]::GetPathRoot($testTemp)).DriveFormat -ne 'NTFS') {
    throw 'The Windows tests need an NTFS temp directory for hard links and private extraction.'
}
$env:APPDATA = $testRoaming
$env:TEMP = $testTemp
$env:TMP = $testTemp
$oneClient = Join-Path $testRoaming 'Polyfrost\OneClient'
python fixtures/oneclient-loaders/setup.py $oneClient
Assert-Exit 'Preparing disposable OneClient targets'

cmd /d /c build.cmd package "$native"
Assert-Exit 'Building ModOrbit and running offline tests'
Add-Type -AssemblyName System.IO.Compression.FileSystem
$appJar = [IO.Compression.ZipFile]::OpenRead((Join-Path $native 'ModOrbit\app\ModOrbit.jar'))
try {
    foreach ($name in 'hotbar.nbt', 'options.txt') {
        $entry = $appJar.GetEntry("game-defaults/$name")
        if (!$entry) { throw "The packaged app is missing $name." }
        $stream = $entry.Open()
        try {
            $embeddedHash = (Get-FileHash -InputStream $stream).Hash
        } finally { $stream.Dispose() }
        $inputHash = (Get-FileHash -LiteralPath (Join-Path $env:MODORBIT_DEFAULTS_DIR $name)).Hash
        if ($embeddedHash -cne $inputHash) { throw "The packaged app changed $name." }
    }
} finally { $appJar.Dispose() }
$clusters = @('Fabric Shared','Forge Legacy','NeoForge Isolated') | ForEach-Object { Join-Path $oneClient "clusters\$_" }
& $java --enable-native-access=ALL-UNNAMED -cp 'dist/ModOrbit.jar' DefaultsGuiTest @clusters
Assert-Exit 'Testing presets, all three loaders, hotbar backup, and the older options skip'

$anotherFixture = Join-Path $scratch 'oneclient-updater'
python fixtures/oneclient-update/setup.py $anotherFixture
Assert-Exit 'Preparing disposable update registry'
& $java --enable-native-access=ALL-UNNAMED -cp 'dist/ModOrbit.jar' UpdateTests (Join-Path $anotherFixture 'clusters\Disposable Fabric')
Assert-Exit 'Testing existing-mod updates'

$assets = (New-Item -Path (Join-Path $scratch 'assets') -ItemType Directory).FullName
$suffix = if ($env:MODORBIT_PERSONAL_INPUT -eq 'true') { '' } else { '-fixture' }
$zip = Join-Path $assets "ModOrbit-2.2-Windows-x64$suffix.zip"
$exe = Join-Path $assets "ModOrbit-2.2-Standalone-Windows-x64$suffix.exe"
[IO.Compression.ZipFile]::CreateFromDirectory((Join-Path $native 'ModOrbit'), $zip, [IO.Compression.CompressionLevel]::Optimal, $true)
$archive = [IO.Compression.ZipFile]::Open($zip, [IO.Compression.ZipArchiveMode]::Update)
try {
    [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive, (Resolve-Path README.md).Path, 'README.md') | Out-Null
} finally { $archive.Dispose() }
$zipHash = (Get-FileHash -LiteralPath $zip -Algorithm SHA256).Hash
python standalone/build.py --zip $zip --sha256 $zipHash --output $exe --msvc
Assert-Exit 'Building standalone EXE and comparing its extracted files to the ZIP'

$zipTest = Join-Path $scratch 'zip smoke'
[IO.Compression.ZipFile]::ExtractToDirectory($zip, $zipTest)
$alone = (New-Item -Path (Join-Path $scratch 'EXE only') -ItemType Directory).FullName
$isolated = Join-Path $alone ([IO.Path]::GetFileName($exe))
Copy-Item -LiteralPath $exe -Destination $isolated
$env:PATH = "$env:SystemRoot\System32;$env:SystemRoot"
Remove-Item Env:JAVA_HOME -ErrorAction SilentlyContinue
if (Get-Command java.exe -ErrorAction SilentlyContinue) { throw 'Java is on the smoke-test PATH' }
function Test-Launch($launcher, $workingDirectory, $screenshot) {
    $process = Start-Process -FilePath $launcher -WorkingDirectory $workingDirectory -ArgumentList @('--smoke', ('"' + $screenshot + '"')) -PassThru -WindowStyle Hidden
    if (!$process.WaitForExit(60000)) {
        Stop-Process -Id $process.Id
        throw 'Launcher did not exit from smoke mode'
    }
    if ($process.ExitCode -ne 0 -or !(Test-Path -LiteralPath $screenshot)) {
        throw "Launcher failed with exit code $($process.ExitCode)"
    }
}
Test-Launch (Join-Path $zipTest 'ModOrbit\ModOrbit.exe') $zipTest (Join-Path $scratch 'zip-smoke.png')
Test-Launch $isolated $alone (Join-Path $scratch 'exe-smoke.png')
if (Get-ChildItem -LiteralPath $testTemp -Directory -Filter 'ModOrbit-*') { throw 'Standalone extraction was left behind' }
@(
    ($zipHash.ToLowerInvariant() + '  ' + [IO.Path]::GetFileName($zip))
    ((Get-FileHash -LiteralPath $exe -Algorithm SHA256).Hash.ToLowerInvariant() + '  ' + [IO.Path]::GetFileName($exe))
) | Set-Content (Join-Path $assets 'SHA256SUMS.txt') -Encoding ascii
"assets=$assets" | Add-Content -LiteralPath $env:GITHUB_OUTPUT -Encoding utf8
"suffix=$suffix" | Add-Content -LiteralPath $env:GITHUB_OUTPUT -Encoding utf8
