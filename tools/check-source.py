"""Validate source layout; --snapshot also verifies the delivered file hashes."""
from pathlib import Path
import argparse, ast, hashlib, json, importlib

root=Path(__file__).resolve().parent.parent
parser=argparse.ArgumentParser();parser.add_argument('--snapshot',action='store_true');parser.add_argument('--imports',action='store_true');args=parser.parse_args()
for file in sorted(root.rglob('*.py')):
    if any(x in file.relative_to(root).parts for x in ['.venv','.work','lib','release-v1.1-fix']):continue
    ast.parse(file.read_text('utf-8-sig'),filename=str(file))
required=['desktop_app/desktop.py','desktop_app/Craft.spec','desktop_app/index.html','desktop_app/candidate.bin','desktop_app/home_entry.webp','desktop_app/audio/wav2wem.exe','desktop_app/audio/vgmstream-cli.exe','初次使用指南.md','requirements.lock','requirements-dev.txt']
for name in required:
    if not (root/name).is_file():raise SystemExit('Missing required file: '+name)
if args.snapshot:
    snapshot=json.loads((root/'SOURCE-MANIFEST.json').read_text('utf8'))
    for row in snapshot['files']:
        file=root/row['path']
        data=file.read_bytes()
        if hashlib.sha256(data).hexdigest()!=row['sha256']:
            # Git can check out LF text as CRLF. Android inputs must stay byte-exact.
            if row['path'].startswith('android_app/') or b'\0' in data or hashlib.sha256(data.replace(b'\r\n',b'\n')).hexdigest()!=row['sha256']:
                raise SystemExit('Snapshot differs: '+row['path'])
if args.imports:
    for module in ['UnityPy','PIL','numpy','cv2','lz4.block','etcpak','astc_encoder','webview','Cryptodome.Cipher.AES','pip._vendor.msgpack']:
        importlib.import_module(module)
print('PASS source syntax, layout'+(', snapshot hashes' if args.snapshot else '')+(', dependency imports' if args.imports else ''))
