"""Build a standalone UTF-8 BAT with an embedded Windows PowerShell GUI."""
from pathlib import Path
import hashlib

root=Path(__file__).resolve().parent
core=(root/'install-core.ps1').read_text('utf8')
ui=(root/'install-ui.ps1').read_text('utf8')
header=r'''@echo off
setlocal DisableDelayedExpansion
set "ATELIER_INSTALLER_SELF=%~f0"
powershell.exe -NoLogo -NoProfile -ExecutionPolicy Bypass -STA -WindowStyle Hidden -Command "$ErrorActionPreference='Stop';try{$t=[IO.File]::ReadAllText($env:ATELIER_INSTALLER_SELF,[Text.Encoding]::UTF8);$script:InstallerSource=($t -split '(?m)^:__ATELIER_POWERSHELL__\r?$',2)[1];if(-not $script:InstallerSource){throw 'Installer payload missing'};& ([scriptblock]::Create($script:InstallerSource))}catch{Add-Type -AssemblyName System.Windows.Forms;[Windows.Forms.MessageBox]::Show($_.Exception.Message,'Shadowverse Atelier Setup')|Out-Null;exit 1}"
if errorlevel 1 echo Installer could not start. Windows PowerShell 5.1 is required.
exit /b
:__ATELIER_POWERSHELL__
'''
target=root.parent/'release-v1.1-fix'/'影之工坊安装器.bat'
target.write_bytes((header+core+'\n#==ATELIER_UI==\n'+ui).replace('\r\n','\n').replace('\n','\r\n').encode('utf8'))
(target.parent/'Shadowverse-Atelier-Installer.bat').write_bytes(target.read_bytes())
packages=list(target.parent.glob('Shadowverse-Atelier*Windows*.zip'))
canonical=target.parent/'Shadowverse-Atelier-v1.1.1-Windows.zip'
if canonical.is_file():
    package=canonical
elif len(packages)==1:
    package=packages[0]
else:
    raise RuntimeError('Expected one Windows release ZIP')
names=['影之工坊.exe',package.name,target.name,'Shadowverse-Atelier-Installer.bat']
(target.parent/'SHA256.txt').write_text('\n'.join(hashlib.sha256((target.parent/n).read_bytes()).hexdigest()+'  '+n for n in names)+'\n','utf8')
print(target)
