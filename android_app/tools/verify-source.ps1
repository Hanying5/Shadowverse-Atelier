param([string]$Root=(Split-Path $PSScriptRoot))
$ErrorActionPreference='Stop'
$Root=[IO.Path]::GetFullPath($Root)
$stream=[IO.MemoryStream]::new()
foreach($input in @(@(Get-ChildItem -LiteralPath "$Root/src","$Root/assets","$Root/native","$Root/vendor","$Root/tools" -Recurse -File)+@(Get-Item -LiteralPath "$Root/AndroidManifest.xml","$Root/build.ps1") | Where-Object { $_.FullName -notmatch '[\\/](__pycache__|\.git)[\\/]' -and $_.Extension -notin '.pyc','.pyo' } | Sort-Object FullName)){
 $name=[Text.Encoding]::UTF8.GetBytes($input.FullName.Substring($Root.Length));$stream.Write($name,0,$name.Length)
 $bytes=[IO.File]::ReadAllBytes($input.FullName);$stream.Write($bytes,0,$bytes.Length)
}
$hash=[Security.Cryptography.SHA256]::Create()
try{'android-1.1.1-'+([BitConverter]::ToString($hash.ComputeHash($stream.ToArray()))).Replace('-','').ToLowerInvariant().Substring(0,12)}finally{$hash.Dispose();$stream.Dispose()}
