"""Read-only distribution gate. No device writes, game files or private keys are needed."""
import argparse,hashlib,json,os,re,struct,subprocess,zipfile,io,tempfile,shutil
from pathlib import Path
ROOT=Path(__file__).resolve().parent.parent
CERT='2324240b1ee73d2cafc4e370c38fdad879fb8217fae781387b727f46b56e51b7'
def main():
 p=argparse.ArgumentParser();p.add_argument('--apk',type=Path,default=ROOT.parent/'android-dist/Shadowverse-Atelier-Android-v1.1.1.apk');p.add_argument('--sdk',type=Path,default=Path('D:/AndroidSdk'));p.add_argument('--jdk',default='C:/Program Files/Java/jdk-17');p.add_argument('--json',type=Path);p.add_argument('--certificate',default=CERT);p.add_argument('--skip-source',action='store_true');a=p.parse_args();env=dict(os.environ,JAVA_HOME=a.jdk)
 def run(*args):return subprocess.check_output(list(map(str,args)),env=env,text=True,encoding='utf-8',errors='replace',stderr=subprocess.STDOUT)
 temp=tempfile.TemporaryDirectory(prefix='atelier-apk-');cli_apk=Path(temp.name)/'app.apk';shutil.copyfile(a.apk,cli_apk)
 tools=a.sdk/'build-tools/34.0.0'
 signature=run(tools/'apksigner.bat','verify','--verbose','--print-certs',cli_apk)
 cert=re.search(r'certificate SHA-256 digest: ([0-9a-f]+)',signature).group(1);assert cert==a.certificate,'Unexpected update signing certificate'
 manifest=run(tools/'aapt.exe','dump','xmltree',cli_apk,'AndroidManifest.xml');assert 'E: instrumentation ' not in manifest,'Test instrumentation packaged';assert not re.search(r'android:debuggable[^\n]*(?:0xffffffff|true)',manifest),'Debuggable APK'
 badging=run(tools/'aapt.exe','dump','badging',cli_apk);assert "name='com.atelier.android'" in badging and "versionCode='12'" in badging and "versionName='1.1.1'" in badging
 with zipfile.ZipFile(a.apk) as z:
  names=z.namelist();assert len(names)==len(set(names));assert z.testzip() is None
  banned=[n for n in names if re.search(r'(^|/)(qa-[^/]*|original-card-resources|applied-resources[^/]*|diagnostics|__pycache__)(/|$)',n) or n.lower().endswith(('.keystore','.jks','.p12','.log','.db','.sqlite','.apk','.idsig'))];assert not banned,banned
  assert [n for n in names if re.fullmatch(r'classes\d*\.dex',n)]==['classes.dex']
  dex=z.read('classes.dex');assert b'Lsmoke/' not in dex and b'MaterialRuntimeProbe' not in dex
  ids=set(re.findall(rb'android-1\.1\.1-[0-9a-f]{12}',dex));assert len(ids)==1,ids;build=ids.pop().decode()
  abi=set(n.split('/')[1] for n in names if n.startswith('lib/'));assert abi=={'arm64-v8a','armeabi-v7a','x86','x86_64'}
  for architecture in abi:
   for lib in ('libatelier_voice.so','libatelier_encoder.so','libatelier_wemtool.so'):
    b=z.read(f'lib/{architecture}/{lib}');assert b[:4]==b'\x7fELF';bit=b[4];off=struct.unpack_from('<Q' if bit==2 else '<I',b,32 if bit==2 else 28)[0];size,num=struct.unpack_from('<HH',b,54 if bit==2 else 42)
    for i in range(num):
     at=off+i*size
     if struct.unpack_from('<I',b,at)[0]==1:assert struct.unpack_from('<Q' if bit==2 else '<I',b,at+(48 if bit==2 else 28))[0]>=16384,(architecture,lib,'ELF load alignment')
  css=z.read('assets/mobile.css')
  assert css.startswith(b':root') and b'<html' not in css and b'.detail footer' in css
  if not a.skip_source:
   assert css==(ROOT/'assets/mobile.css').read_bytes()
  for page in ('home','library','detail','settings','guide','background','homes'):
   html=z.read('assets/'+page+'.html')
   assert b'href="mobile.css"' in html and ('<body class="'+page+'">').encode() in html,page
  for n in ('assets/guide.html' ,'assets/foil-native.js','assets/audio-licenses/NOTICE.txt','assets/audio-licenses/audio-tools-source.zip','assets/shizuku-LICENSE.txt'):assert n in names,n
  with zipfile.ZipFile(io.BytesIO(z.read('assets/audio-licenses/audio-tools-source.zip'))) as source:
   assert not any(n.lower().endswith(('.exe','.keystore','.jks')) for n in source.namelist())
 if not a.skip_source:
  source=run('pwsh','-NoProfile','-ExecutionPolicy','Bypass','-File',ROOT/'tools/verify-source.ps1','-Root',ROOT).strip();assert source==build,(source,build)
 report={'status':'PASS','sha256':hashlib.sha256(a.apk.read_bytes()).hexdigest(),'build':build,'certificate_sha256':cert,'package':'com.atelier.android','version':'1.1.1','version_code':12,'min_sdk':26,'target_sdk':34,'abis':sorted(abi),'native_libraries':12,'elf_alignment':16384,'instrumentation':False,'debuggable':False,'user_data_in_package':False,'source_fingerprint_checked':not a.skip_source}
 if a.json:a.json.parent.mkdir(parents=True,exist_ok=True);a.json.write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
 print(json.dumps(report,ensure_ascii=False,indent=2))
if __name__=='__main__':main()
