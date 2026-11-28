# ZReader

Zekalryn 开发的原生 Android 本地小说阅读器，面向中文长篇 TXT 和 EPUB。仓库名称为 zekal-reader，应用标识为 com.zkryn.reader。当前版本 0.1.0 支持通过系统文件选择器批量导入本地 TXT，显示文字封面和已保存的阅读进度。单击封面直接从上次位置阅读，长按可重命名或移出书架；顶部可按导入时间、书名和进度排序。阅读页支持自动识别及手动切换编码、按章节目录跳转、点击翻页、连续纵向滚动和恢复上次阅读位置。阅读设置中可以切换阅读方式并调整字号和行距。后续计划见 [开发路线](ROADMAP.md)。

## 本地构建

安装 Android SDK Platform 37、Build Tools 36.0.0 和 JDK 25。在 Android Studio 中打开仓库根目录并选择对应的 Gradle JDK。命令行构建时将 JAVA_HOME 指向 JDK，由 Android Studio 生成 local.properties 或使用 ANDROID_HOME 指定 SDK。

在 Windows PowerShell 的仓库根目录执行：

```powershell
.\gradlew.bat :app:testDebugUnitTest :app:assembleDebug
```

首次构建需要取得 Gradle 与编译依赖。缓存齐全后可添加 --offline。产物位于 app/build/outputs/apk/debug/app-debug.apk，最低运行版本为 Android 8.0（API 26）。应用运行完全离线。

命令行执行 `.\gradlew.bat :app:assembleRelease` 可生成未签名 Release APK。真机覆盖安装时，在 Android Studio 使用原发布密钥生成签名 APK。

## 代码组织

保留单一 app 模块，按职责分包，随功能落地创建目录。

| com.zkryn.reader 下的位置 | 职责 | 阶段 |
| --- | --- | --- |
| MainActivity.kt | Android 入口、系统窗口和主题装配 | 已有 |
| ui/bookshelf、ui/theme | 书架展示与统一 Material 3 主题 | 已有 |
| parser/epub | 从本地 EPUB 解析章节、文本与资源 | 规划 |
| reader、ui/reader | TXT 分段解码、章节索引和正文偏移寻址；阅读页面负责目录、编码设置和翻页 | 已有 |
| data | SAF 文件读取授权、Room 书架记录及进度字段 | 已有 |

Room 2.8.4 保存文档 URI、显示书名、导入时间和进度，以 URI 主键避免重复记录。KSP 2.3.9 在构建时生成数据库实现。两者采用 Apache-2.0。TXT 封面由书名和稳定配色在本地生成；新书初始进度为 0%。重新选择同一文档可恢复读取授权，文件移动后若系统返回新 URI，可重新导入并移除旧记录。EPUB 方案在样书兼容性和资源开销评估后确定。

## 许可

正式许可条款待作者确认。
