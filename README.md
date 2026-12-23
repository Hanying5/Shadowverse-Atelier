# 影之工坊 · Shadowverse Atelier v1.1.1

《影之诗：超凡世界》Windows 本地资源编辑工具。支持国服与国际服。两服的路径、配置、模组和备份分别保存。

[下载正式版](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier/releases) · [反馈问题](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier/issues)

## 使用程序

[查看 v1.1.1 更新说明](docs/release/v1.1.1.md)。[Android 版已迁至独立仓库](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android)。旧版 APK 仍保留在原发布页。

普通用户从 Releases 下载 `Shadowverse-Atelier-Installer.bat`，或下载 Windows 分发 ZIP 解压运行。更新前关闭工坊，保留原来的“影之工坊数据”和备份目录。

GitHub 自动生成的 **Source code** 是开发源码，不能直接当作安装包运行。

## v1.1 功能

- 卡面、横幅、纹章、信仰、语音、自定义卡名和战场取景编辑；支持商店异画、分层卡图及闪卡效果。
- 背景替换、标准／兼容模式，及 04、05、101、108 场景修复。
- 主界面替换，同步画面依赖、点击反馈语音和字幕。
- 国服／国际服模式与模组转换；配置导入、全部／单卡导出、备份和还原。
- 更新后的文本与取景恢复、卡牌悬停预览、错误日志导出。

完整说明见 [使用指南](初次使用指南.md) 和 [v1.1 更新日志](影之工坊v1.1更新日志.md)。资源替换以本地已下载的游戏资源为基础；游戏更新改变资源结构时仍需检查兼容性。

## 源码开发

当前已核对的开发环境为 **Windows x64、CPython 3.13.2**。需要 Windows 的 WebView2 运行时。

```powershell
py -3.13 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements-dev.txt
.\.venv\Scripts\python.exe tools/check-source.py
.\.venv\Scripts\python.exe desktop_app/desktop.py
```

`requirements.lock` 固定运行依赖，`requirements-dev.txt` 另含打包工具。无需复制整理者电脑上的 `desktop_app/lib`。

### 构建 Windows 分发包

```powershell
.\.venv\Scripts\python.exe maintenance/build-release.py
.\.venv\Scripts\python.exe maintenance/verify-release.py
```

构建缓存位于 `.work/build`，成品位于**本项目根目录下**的 `release-v1.1-fix`。源码包放在外层分发目录时，构建不会直接覆盖外层现有程序或用户数据。

只重建安装器时，先确保本项目的 `release-v1.1-fix` 内已有 EXE 和 Windows ZIP，再运行：

```powershell
.\.venv\Scripts\python.exe installer/build_installer.py
```

## 目录

| 路径 | 内容 |
| --- | --- |
| `desktop_app/` | PC 后端、前端、打包配置及必要运行素材 |
| `desktop_app/audio/` | 程序调用的音频编码／解码工具及 DLL |
| `desktop_app/编码器许可证/` | 现有编码器许可证、说明和对应源码归档 |
| `installer/` | 独立 BAT 安装器的 PowerShell 源码与生成脚本 |
| `maintenance/` | 构建与分发校验入口 |
| `docs/` | 构建、发布、使用及来源核对说明 |
| `tools/` | 源码校验和复制到现有 Git 仓库的辅助脚本 |
| `licenses/` | Python 依赖的许可证副本与版本记录 |

安卓源码、构建脚本、依赖和取景测试见 [Shadowverse-Atelier-Android](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android)，详见 [Android 构建与回归](https://github.com/shenbanshenban9-cmyk/Shadowverse-Atelier-Android/blob/main/docs/Android.md)。

## 上传源码与发布

按 [Git 上传与发布流程](docs/Git上传与发布流程.md) 操作。优先克隆现有仓库，再覆盖本项目文件，保留仓库历史。不需要强制推送。

安装器直接检索最新正式 Release 的 Windows 附件，**不依赖 `installer-release.json`**。Windows Release 应附 Windows ZIP 和独立安装器；源码 ZIP 是单独的可选附件。

第三方授权见 [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)。本次整理没有为原创代码新增开源许可证。
