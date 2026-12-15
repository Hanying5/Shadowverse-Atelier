# Android v1.1.1

使用 PowerShell 7、Python 3、JDK 17、Android SDK platform 34、build-tools 34.0.0、NDK 26.3.11579264 和 Go 1.23.3，在仓库根目录运行下列命令。签名密钥和密码由构建者在本机配置。自行签名的 APK 无法覆盖官方签名版本。校验自签名包时请传入对应的证书 SHA256。

```powershell
pwsh -File android_app/build.ps1 -Sdk D:/AndroidSdk -Jdk 'C:/Program Files/Java/jdk-17' -Go D:/Go/bin/go.exe -SigningKeystore $env:ATELIER_ANDROID_KEYSTORE
python android_app/tools/verify-release.py
```

原生组件的授权和源码位于 android_app/vendor、android_app/native 和 android_app/assets/audio-licenses。构建会使用 desktop_app 下的共用素材及 UnityPy 许可证。

## 取景回归

使用本地未修改的 11.10.15 主表副本。测试仅在内存内改写表，验证三组卡的取景。主表不随源码分发。

```powershell
python maintenance/test_shared_fields.py $master
javac -encoding UTF-8 -d .work/test android_app/src/MasterTable.java maintenance/SharedFieldTest.java
java -cp .work/test com.atelier.android.SharedFieldTest $master
```
