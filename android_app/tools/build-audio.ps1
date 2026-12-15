param([string]$Sdk='D:/AndroidSdk',[string]$Go='')
$ErrorActionPreference='Stop'
$root=Split-Path $PSScriptRoot
$workspace=Split-Path $root
if(!$Go){$Go=Join-Path $workspace '.work/android-v1.1/toolchains/go/bin/go.exe'}
$build=Join-Path $workspace '.work/android-v1.1/build'
$clang=Join-Path $Sdk 'ndk/26.3.11579264/toolchains/llvm/prebuilt/windows-x86_64/bin/clang.exe'
$sources=@('mdct','smallft','block','envelope','window','lsp','lpc','analysis','synthesis','psy','info','floor1','floor0','res0','mapping0','registry','codebook','sharedbook','lookup','bitrate','vorbisenc') | ForEach-Object {Join-Path $root "vendor/aotuv/lib/$_.c"}
$sources+=@("$root/vendor/libogg/src/bitwise.c","$root/vendor/libogg/src/framing.c","$root/native/encode_audio.c")
$env:GOCACHE=Join-Path $workspace '.work/android-v1.1/go-cache'
foreach($abi in @(@('arm64-v8a','aarch64-linux-android26','arm64'),@('armeabi-v7a','armv7a-linux-androideabi26','arm'),@('x86_64','x86_64-linux-android26','amd64'),@('x86','i686-linux-android26','386'))){
 $out=Join-Path $build ('lib/'+$abi[0]);New-Item -ItemType Directory -Force $out | Out-Null
 & $clang "--target=$($abi[1])" -O2 -fPIC -shared '-Wl,-z,max-page-size=16384' '-Wl,-s' "-I$root/vendor/libogg/include" "-I$root/vendor/aotuv/include" "-I$root/vendor/aotuv/lib" @sources -lm -o "$out/libatelier_encoder.so"
 if($LASTEXITCODE -ne 0){throw 'aoTuV native encoder build failed'}
 $env:GOOS='android';$env:GOARCH=$abi[2];$env:CGO_ENABLED='1';$env:CC="$clang --target=$($abi[1])";$env:GOARM='7'
 Push-Location "$root/vendor/wav2wem"
 try{& $Go build -buildmode=pie -ldflags '-s -w -extldflags=-Wl,-z,max-page-size=16384' -o "$out/libatelier_wemtool.so" ./cmd/android-wem;if($LASTEXITCODE -ne 0){throw 'WEM tool build failed'}}finally{Pop-Location}
}
