"""Refresh source archive for the independently packaged Android audio tools."""
from pathlib import Path
import zipfile
root=Path(__file__).resolve().parent.parent
target=root/'assets/audio-licenses/audio-tools-source.zip'
with zipfile.ZipFile(target,'w',zipfile.ZIP_DEFLATED) as out:
    def add(file,name):
        info=zipfile.ZipInfo(name,date_time=(1980,1,1,0,0,0))
        info.compress_type=zipfile.ZIP_DEFLATED
        info.external_attr=0o100644<<16
        out.writestr(info,file.read_bytes())
    for package in ('wav2wem','aotuv','libogg','ww2ogg'):
        for file in sorted((root/'vendor'/package).rglob('*')):
            if file.is_file() and '.git' not in file.parts:
                add(file,file.relative_to(root).as_posix())
    for name in ('native/encode_audio.c','tools/build-audio.ps1','tools/update-audio-sources.py','assets/audio-licenses/NOTICE.txt'):
        add(root/name,name)
print('Refreshed',target)
