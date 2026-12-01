简体中文 · [English](README.en.md)

## 关于 ZReader

ZReader 是一款轻量、开源、完全离线的 Android 本地阅读器，支持 TXT 与 EPUB 格式，专注于极致中文阅读体验。

采用独立实现的中文排版引擎，精细处理文字布局、标点禁则、字距调节与页面对齐，兼顾排版质量、运行效率和屏幕空间利用，为长篇小说阅读而设计。

内置完整的本地备份与恢复系统，支持书架、阅读进度、书签及个性化设置的跨设备迁移。通过文件指纹识别与重新关联机制，即使书籍更名或移动目录，也能准确恢复原有阅读数据。

ZReader 不申请网络权限，不包含广告、追踪、在线书源及云端服务。所有书籍与阅读数据均保存在本地，由用户自主掌控。

以精细排版、流畅交互和极简设计为核心，摒弃不必要的功能与干扰，专注于阅读本身。

让阅读回归纯粹。

## 无缝迁移与数据恢复

ZReader 内置独立设计的本地备份与恢复系统，让阅读数据不再受设备、文件路径和存储位置的限制。

- 完整数据迁移： 支持书架记录、阅读进度、书签、个性化设置、自定义章节规则及书架背景的备份与恢复。
- 文件指纹识别： 基于 SHA-256 内容指纹匹配原始书籍，即使文件被重命名或移动至其他目录，仍可准确重新关联。
- 批量自动关联： 恢复备份后，通过授权本地目录自动匹配书籍，无需逐本重新导入。
- 重复恢复保护： 避免重复书籍和书签，保留本机已有阅读进度。
- 事务恢复机制： 通过完整性校验、持久化事务日志和异常回滚机制，保障恢复过程中的数据一致性。
- 完全离线： 无需账号、云端服务或网络连接，备份文件由用户自行管理。

无论是更换设备、重新安装应用，还是整理本地书籍目录，只需保留原始书籍与备份文件，即可延续原有的阅读记录。

备份文件采用独立的 ".zreader" 格式，内部使用标准 ZIP 结构，不包含原始书籍文件，未经加密。


## 下载与安装

支持 Android 8.0 及以上版本。

官方网站：
[read.zkryn.com](https://read.zkryn.com)

[GitHub Releases](https://github.com/btkrc/ZReader/releases/latest)

[Gitee Releases](https://gitee.com/btkrc/ZReader/releases/latest)

*若Gitee下载的 APK 被自动添加 ".zip" 后缀，删除 ".zip" 后即可安装，无需解压。*


## 本地构建

### 环境要求

安装 Android SDK Platform 37、Build Tools 36.0.0 和 JDK 25。使用 Android Studio 时，打开仓库根目录并将 Gradle JDK 设为 JDK 25。通过命令行构建时，将 `JAVA_HOME` 指向 JDK。SDK 路径可由 Android Studio 写入 `local.properties`，也可通过 `ANDROID_HOME` 指定。

首次构建需要下载 Gradle 与编译依赖。缓存齐全后可在命令末尾添加 `--offline`。

### 构建与测试

在仓库根目录运行 JVM 单元测试并构建 Debug APK。

**Windows（PowerShell）**

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

**Linux**

```sh
sh ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

**macOS**

```sh
sh ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Debug APK 位于 `app/build/outputs/apk/debug/app-debug.apk`。应用最低支持 Android 8.0（API 26），运行时完全离线。

### 构建 Release

在仓库根目录构建未签名 Release APK。

**Windows（PowerShell）**

```powershell
.\gradlew.bat :app:assembleRelease
```

**Linux**

```sh
sh ./gradlew :app:assembleRelease
```

**macOS**

```sh
sh ./gradlew :app:assembleRelease
```

未签名 Release APK 位于 `app/build/outputs/apk/release/app-release-unsigned.apk`。覆盖安装已发布版本时，请在 Android Studio 中使用同一发布密钥生成签名 APK。

**构建说明： 本项目暂未实现可复现构建（Reproducible Builds）。由于构建环境、工具链及签名密钥等因素，自行编译的 APK 与官方发行版的 SHA-256 哈希值可能不同。**

## 代码组织

项目使用单一 `app` 模块，Kotlin 源码按职责分包。

| `com.zkryn.reader` 下的位置 | 职责 |
| --- | --- |
| `MainActivity.kt` | Android 入口、系统窗口和主题装配 |
| `ui/bookshelf`、`ui/theme` | 书架展示与统一 Material 3 主题 |
| `reader` | TXT 分段解码与章节索引，EPUB 容器、目录、正文及本地资源解析 |
| `ui/reader` | 共享中文排版、目录、阅读设置、翻页与连续滚动 |
| `data` | SAF 文件授权、Room 书架及阅读数据存储 |
| `backup` | 本地备份与恢复、书籍指纹及源文件关联 |

## 许可

ZReader 自有源码采用 GNU 通用公共许可证第 3 版（GPL-3.0-only）。英文原文见 [LICENSE](LICENSE)。第三方组件沿用各自的版权声明和许可证。应用「关于」页可离线查看项目许可证、第三方 Apache 2.0 许可证，以及 Protobuf 和 RE2/J 的 BSD-3-Clause 声明。

## 关于命名

Z 代表 Zero：零网络、零广告、零追踪。

当然，你也可以叫它「零阅」。


## 关于作者

ZReader 由独立开发者 Zekalryn 开发及维护。

- 个人博客：[zkryn.com](https://www.zkryn.com)
- GitHub：[btkrc](https://github.com/btkrc)

Copyright © 2026 Zekalryn.
