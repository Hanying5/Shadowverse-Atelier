"""Build and deliver only to release-v1.1-fix; preserve all local user data."""
from pathlib import Path
import argparse,os,shutil,subprocess,sys,zipfile

root=Path(__file__).resolve().parent.parent
parser=argparse.ArgumentParser();parser.add_argument('--package-only',action='store_true');args=parser.parse_args()
build=root/'.work/build';staged=build/'staged/影之工坊.exe';release=root/'release-v1.1-fix'
release.mkdir(parents=True,exist_ok=True)
for name in ['使用说明.md','issue核查与修复说明.md','安装器使用与发布说明.md']:
    shutil.copyfile(root/'docs/release'/name,release/name)
shutil.copytree(root/'desktop_app/编码器许可证',release/'编码器许可证',dirs_exist_ok=True)

if not args.package_only:
    subprocess.run([sys.executable,'-m','PyInstaller','--noconfirm','--distpath',str(build/'staged'),'--workpath',str(build/'cache'),str(root/'desktop_app/Craft.spec')],cwd=root,check=True)
if not staged.is_file():raise SystemExit('No staged EXE; run without --package-only first.')
temp=release/'影之工坊.exe.update';shutil.copyfile(staged,temp);os.replace(temp,release/'影之工坊.exe')
shutil.copyfile(root/'影之工坊v1.1更新日志.md',release/'更新日志.md')
name='Shadowverse-Atelier-v1.1.1-Windows.zip';temp=release/(name+'.update')
files=[release/n for n in ['影之工坊.exe','使用说明.md','更新日志.md','issue核查与修复说明.md']]
files+=sorted((release/'编码器许可证').rglob('*'))
with zipfile.ZipFile(temp,'w',zipfile.ZIP_DEFLATED,compresslevel=6) as package:
    for file in files:
        if file.is_file():package.write(file,file.relative_to(release))
with zipfile.ZipFile(temp) as package:
    assert package.testzip() is None
    assert package.read('影之工坊.exe')==staged.read_bytes()
os.replace(temp,release/name)
subprocess.run([sys.executable,str(root/'installer/build_installer.py')],cwd=root,check=True)
subprocess.run([sys.executable,str(root/'maintenance/verify-release.py')],cwd=root,check=True)
print('Delivered:',release)
