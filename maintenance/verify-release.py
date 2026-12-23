from pathlib import Path
import hashlib,zipfile

root=Path(__file__).resolve().parent.parent/'release-v1.1-fix'
with zipfile.ZipFile(root/'Shadowverse-Atelier-v1.1.1-Windows.zip') as package:
    assert package.testzip() is None
    assert package.read('影之工坊.exe')==(root/'影之工坊.exe').read_bytes()
    assert not any('影之工坊数据' in name for name in package.namelist())
for line in (root/'SHA256.txt').read_text('utf8').splitlines():
    digest,name=line.split('  ',1)
    assert hashlib.sha256((root/name).read_bytes()).hexdigest()==digest,name
print('PASS current EXE, ZIP integrity, user data exclusion and SHA-256')
