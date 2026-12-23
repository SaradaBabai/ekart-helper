$ErrorActionPreference = "Stop"

$projDir = $PSScriptRoot
$sdkDir = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { "$env:LOCALAPPDATA\Android\Sdk" }
$buildTools = Get-ChildItem -Directory "$sdkDir\build-tools" | Sort-Object Name -Descending | Select-Object -First 1 -ExpandProperty FullName
$platformJar = "$sdkDir\platforms\android-34\android.jar"
if (-not (Test-Path $platformJar)) {
    $platformJar = Get-ChildItem -Directory "$sdkDir\platforms" | Sort-Object Name -Descending | Select-Object -First 1 | ForEach-Object { "$($_.FullName)\android.jar" }
}

$aapt2 = "$buildTools\aapt2.exe"
$d8 = "$buildTools\d8.bat"
$zipalign = "$buildTools\zipalign.exe"
$apksigner = "$buildTools\apksigner.bat"

$buildDir = "$projDir\build"
$resZipDir = "$buildDir\res_compiled"
$genDir = "$buildDir\gen"
$classesDir = "$buildDir\classes"
$dexDir = "$buildDir\dex"
$outApkDir = "$projDir\apk"

if (Test-Path $buildDir) { Remove-Item -Recurse -Force $buildDir }
New-Item -ItemType Directory -Force -Path $resZipDir, $genDir, $classesDir, $dexDir, $outApkDir | Out-Null

Write-Host "1. Compiling resources with aapt2..."
& $aapt2 compile --dir "$projDir\app\src\main\res" -o "$resZipDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "2. Linking resources & generating R.java..."
$unalignedApk = "$buildDir\unaligned.apk"
& $aapt2 link `
    -I $platformJar `
    --manifest "$projDir\app\src\main\AndroidManifest.xml" `
    --java $genDir `
    -o $unalignedApk `
    "$resZipDir\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "3. Compiling Java sources..."
$javaFiles = @(Get-ChildItem -Recurse -Path "$projDir\app\src\main\java", $genDir -Filter "*.java" | ForEach-Object { $_.FullName })
javac --release 8 -encoding UTF-8 -classpath $platformJar -d $classesDir $javaFiles
if ($LASTEXITCODE -ne 0) { throw "javac failed" }

Write-Host "4. Dexing classes with d8..."
$classFiles = @(Get-ChildItem -Recurse -Path $classesDir -Filter "*.class" | ForEach-Object { $_.FullName })
& $d8 --min-api 26 --lib $platformJar --output $dexDir $classFiles
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }

Write-Host "5. Adding classes.dex to APK..."
Copy-Item "$dexDir\classes.dex" "$buildDir\classes.dex"
python -c "import zipfile; z=zipfile.ZipFile(r'$unalignedApk','a',zipfile.ZIP_DEFLATED); z.write(r'$buildDir\classes.dex','classes.dex'); z.close()"
if ($LASTEXITCODE -ne 0) { throw "Adding classes.dex failed" }

Write-Host "6. Aligning APK..."
$alignedApk = "$buildDir\aligned.apk"
& $zipalign -f -p 4 $unalignedApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "7. Ensuring debug keystore..."
$keystore = "$projDir\debug.keystore"
if (-not (Test-Path $keystore)) {
    keytool -genkeypair -v -keystore $keystore -storepass android -alias androiddebugkey -keypass android -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=EkartFastHelper,O=Android,C=IN"
    if ($LASTEXITCODE -ne 0) { throw "keytool failed" }
}

Write-Host "8. Signing APK..."
$finalApk = "$outApkDir\EkartFastHelper.apk"
& $apksigner sign --ks $keystore --ks-pass pass:android --key-pass pass:android --out $finalApk $alignedApk
if ($LASTEXITCODE -ne 0) { throw "apksigner failed" }

Write-Host "9. Verifying APK signature..."
& $apksigner verify --verbose $finalApk
if ($LASTEXITCODE -ne 0) { throw "apksigner verify failed" }

Get-Item $finalApk | Select-Object FullName, Length
