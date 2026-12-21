# 本地构建说明 / Building from Source

本工程采用轻量化纯 Java + Python 构建脚本，无需配置 Gradle 缓存即可快速编译打包。

## 环境要求 / Prerequisites

- Windows 10/11（其他平台可自行准备 Android SDK 36+ 与 Build Tools 36+ 并设置 `ANDROID_HOME`）
- Python 3.10+
- JDK 17+（可通过 `JAVA_HOME` 指定路径）

## 构建步骤 / Build Commands

```powershell
# 1. 下载 Android SDK Platform 36、Build Tools 36 与 libxposed API/Service 102
python setup_tools.py

# 2. 编译、自动执行主机单元测试、DEX 打包、资源编译、对齐与签名
python build.py

# 3. 打包 Release 源码归档与 SHA-256 校验文件
python package_release.py
```

构建产物位于 `dist/` 目录：
- `dist/OneHandedMode-1.2.5.apk`
- `dist/OneHandedMode-1.2.5-source.zip`
- `dist/OneHandedMode-1.2.5-SHA256SUMS.txt`

首次构建会在 `tools/local-signing/` 自动生成本地签名密钥（不包含在源码归档中）。如需覆盖安装自己此前编译的版本，请妥善保留该签名密钥。
