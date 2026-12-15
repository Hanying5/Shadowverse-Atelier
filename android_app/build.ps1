param(
 [string]$Sdk = 'D:\AndroidSdk',
 [string]$Jdk = 'C:\Program Files\Java\jdk-17',
 [string]$Go = '',
 [string]$SigningKeystore = $env:ATELIER_ANDROID_KEYSTORE,
 [string]$SigningStorePassword = $env:ATELIER_ANDROID_STORE_PASSWORD,
 [string]$SigningKeyPassword = $env:ATELIER_ANDROID_KEY_PASSWORD,
 [string]$SigningKeyAlias = 'atelier'
)
$ErrorActionPreference='Stop'
function Run($Program,[string[]]$Arguments) {
 & $Program @Arguments
 if($LASTEXITCODE -ne 0){throw "$Program failed with exit code $LASTEXITCODE"}
}
$root=$PSScriptRoot
$build=Join-Path (Split-Path $root) '.work/android-v1.1/build'
$classes=Join-Path $build 'classes'
$dex=Join-Path $build 'dex'
$dist=Join-Path (Split-Path $root) 'android-dist'
# Only these generated staging directories may be recreated; user data and keys stay outside.
foreach($stage in @('classes','dex','assets')){
 $stagePath=[IO.Path]::GetFullPath((Join-Path $build $stage))
 $buildPath=[IO.Path]::GetFullPath($build).TrimEnd('\')+'\'
 if(!$stagePath.StartsWith($buildPath,[StringComparison]::OrdinalIgnoreCase)){throw 'Build staging path escaped cache root'}
 if(Test-Path -LiteralPath $stagePath){Remove-Item -LiteralPath $stagePath -Recurse -Force}
 New-Item -ItemType Directory -Force $stagePath | Out-Null
}
if(!$SigningKeystore){$SigningKeystore=Join-Path $root 'build/development.keystore'}
if(!(Test-Path -LiteralPath $SigningKeystore -PathType Leaf)){throw 'Signing key is missing. Supply the existing keystore; a new update key will not be generated automatically.'}
if(!$SigningStorePassword){$SigningStorePassword='android'}
if(!$SigningKeyPassword){$SigningKeyPassword=$SigningStorePassword}

New-Item -ItemType Directory -Force $classes,$dex,$dist | Out-Null
$env:JAVA_HOME=$Jdk
$tools=Join-Path $Sdk 'build-tools\34.0.0'
$platform=Join-Path $Sdk 'platforms\android-34\android.jar'
& "$root/tools/build-audio.ps1" -Sdk $Sdk -Go $Go
if($LASTEXITCODE -ne 0){throw 'Audio toolchain build failed'}
$shizuku=@(Get-ChildItem -LiteralPath "$root/vendor/shizuku" -Filter '*.jar')
$classpath=$platform+';'+($shizuku.FullName -join ';')
Run 'python' @("$root/tools/update-audio-sources.py")
$identityStream=[IO.MemoryStream]::new()
foreach($input in @(@(Get-ChildItem -LiteralPath "$root/src","$root/assets","$root/native","$root/vendor","$root/tools" -Recurse -File)+@(Get-Item -LiteralPath "$root/AndroidManifest.xml","$root/build.ps1") | Where-Object { $_.FullName -notmatch '[\\/](__pycache__|\.git)[\\/]' -and $_.Extension -notin '.pyc','.pyo' } | Sort-Object FullName)){
 $relative=$input.FullName.Substring($root.Length)
 $nameBytes=[Text.Encoding]::UTF8.GetBytes($relative)
 $identityStream.Write($nameBytes,0,$nameBytes.Length)
 $content=[IO.File]::ReadAllBytes($input.FullName)
 $identityStream.Write($content,0,$content.Length)
}
$identityHash=[Security.Cryptography.SHA256]::Create()
try{$buildId=([BitConverter]::ToString($identityHash.ComputeHash($identityStream.ToArray()))).Replace('-','').ToLowerInvariant().Substring(0,12)}finally{$identityHash.Dispose();$identityStream.Dispose()}
$buildInfo=Join-Path $build 'BuildInfo.java'
[IO.File]::WriteAllText($buildInfo,('package com.atelier.android; final class BuildInfo { static final String ID="android-1.1.1-'+$buildId+'"; }'),[Text.UTF8Encoding]::new($false))
$sources=@(Get-ChildItem -LiteralPath (Join-Path $root 'src') -Filter '*.java')
foreach($file in $sources){
 $value=[IO.File]::ReadAllText($file.FullName)
 [IO.File]::WriteAllText($file.FullName,$value,[Text.UTF8Encoding]::new($false))
}
Run "$Jdk\bin\javac.exe" (@('--release','8','-encoding','UTF-8','-classpath',$classpath,'-d',$classes)+$sources.FullName+@($buildInfo))
Run "$Jdk\bin\jar.exe" @('cf',"$build\classes.jar",'-C',$classes,'.')
Run "$tools\d8.bat" (@('--lib',$platform,'--min-api','26','--output',$dex,"$build\classes.jar")+$shizuku.FullName)
$assets=Join-Path $build 'assets'
$hero=Join-Path $assets 'hero'
New-Item -ItemType Directory -Force $assets,$hero | Out-Null
Copy-Item -LiteralPath "$root/assets/audio-licenses" -Destination $assets -Recurse -Force
Copy-Item -LiteralPath "$root\assets\home.html" -Destination $assets -Force
foreach($page in @("library","detail","settings","background","guide","homes")){Copy-Item -LiteralPath "$root/assets/$page.html" -Destination $assets -Force}
Copy-Item -LiteralPath (Join-Path (Split-Path $root) 'desktop_app/home_entry.webp') -Destination "$assets/cover-home.webp" -Force
Copy-Item -LiteralPath "$root/assets/voice.js" -Destination $assets -Force
Copy-Item -LiteralPath "$root/assets/mobile.css" -Destination $assets -Force
Copy-Item -LiteralPath "$root/assets/foil-webgl.js" -Destination "$assets/foil-webgl.js" -Force
Copy-Item -LiteralPath "$root/assets/foil-native.js" -Destination "$assets/foil-native.js" -Force
Copy-Item -LiteralPath "$root/vendor/shizuku/LICENSE" -Destination "$assets/shizuku-LICENSE.txt" -Force
foreach($pair in @(@("tile0.webp","cover-card.webp"),@("tile1.webp","cover-stage.webp"))){
 Copy-Item -LiteralPath (Join-Path (Split-Path $root) ("desktop_app/hero1223/"+$pair[0])) -Destination (Join-Path $assets $pair[1]) -Force
}
Copy-Item -LiteralPath (Join-Path (Split-Path $root) 'desktop_app\candidate.bin') -Destination "$assets\bundle.bin" -Force
foreach($name in @('class_1223.skel','hero.atlas','hero.png','spine-player.min.css','spine-player.min.js','LICENSE')){
 Copy-Item -LiteralPath (Join-Path (Split-Path $root) "desktop_app\hero1223\$name") -Destination $hero -Force
}
Copy-Item -LiteralPath "$root/vendor/ww2ogg/packed_codebooks_aoTuV_603.bin" -Destination $assets -Force
Copy-Item -LiteralPath "$root/vendor/texture-decoder/LICENSE" -Destination "$assets/texture-decoder-license.txt" -Force
Copy-Item -LiteralPath "$root/vendor/ww2ogg/COPYING" -Destination "$assets/ww2ogg-license.txt" -Force
Copy-Item -LiteralPath (Join-Path (Split-Path $root) 'desktop_app/lib/unitypy-1.25.4.dist-info/licenses/LICENSE') -Destination "$assets/unitypy-license.txt" -Force
Run "$tools\aapt.exe" @('package','-f','-M',"$root\AndroidManifest.xml",'-I',$platform,'-A',$assets,'-S',"$root\res",'-F',"$build\unsigned.apk")
$compiler=Join-Path $Sdk 'ndk/26.3.11579264/toolchains/llvm/prebuilt/windows-x86_64/bin/clang++.exe'
$ww=Join-Path $root 'vendor/ww2ogg/src'
$nativeInputs=@(Get-ChildItem -LiteralPath "$root/native","$root/vendor/texture-decoder",$ww -Recurse -File | Where-Object { $_.Extension -in '.cpp','.c','.h' })
$nativeNewest=($nativeInputs | Sort-Object LastWriteTimeUtc -Descending | Select-Object -First 1).LastWriteTimeUtc
foreach($target in @(@('arm64-v8a','aarch64-linux-android26'),@('armeabi-v7a','armv7a-linux-androideabi26'),@('x86_64','x86_64-linux-android26'),@('x86','i686-linux-android26'))){
 $entry="lib/$($target[0])/libatelier_voice.so"
 $lib=Join-Path $build $entry
 New-Item -ItemType Directory -Force (Split-Path $lib) | Out-Null
 if(!(Test-Path -LiteralPath $lib) -or (Get-Item -LiteralPath $lib).LastWriteTimeUtc -lt $nativeNewest){
  Run $compiler @("--target=$($target[1])",'-O2','-fPIC','-shared','-static-libstdc++','-Wl,-z,max-page-size=16384','-Wl,-s',"-I$ww","$root/native/voice.cpp","-I$root/vendor/texture-decoder","$root/native/texture.cpp","$root/vendor/texture-decoder/astc.cpp","$ww/wwriff.cpp","$ww/codebook.cpp","$ww/crc.c",'-o',$lib)
 }
 Push-Location $build
 try{Run "$tools/aapt.exe" @('add',"$build/unsigned.apk",$entry)}finally{Pop-Location}
 foreach($audioLib in @('libatelier_encoder.so','libatelier_wemtool.so')){
  Push-Location $build
  try{Run "$tools/aapt.exe" @('add',"$build/unsigned.apk",("lib/"+$target[0]+"/"+$audioLib))}finally{Pop-Location}
 }
}
Push-Location $dex
try{Run "$tools\aapt.exe" @('add',"$build\unsigned.apk",'classes.dex')}finally{Pop-Location}
Run "$tools\zipalign.exe" @('-f','4',"$build\unsigned.apk","$build\aligned.apk")
$apk=Join-Path $dist 'Shadowverse-Atelier-Android-v1.1.1.apk'
Run "$tools\apksigner.bat" @('sign','--ks',$SigningKeystore,'--ks-key-alias',$SigningKeyAlias,'--ks-pass',('pass:'+$SigningStorePassword),'--key-pass',('pass:'+$SigningKeyPassword),'--out',$apk,"$build\aligned.apk")
Run "$tools\apksigner.bat" @('verify','--verbose',$apk)
Get-Item -LiteralPath $apk | Select-Object FullName,Length


