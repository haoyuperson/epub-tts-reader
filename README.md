# 听书（EPUB TTS Reader）

一个安卓电子书朗读 App：导入 EPUB 电子书，用自然的中文语音朗读，支持锁屏和后台持续播放。

## 功能

- **书架**：封面网格、显示阅读进度；点击右下角“导入”通过系统文件选择器添加 `.epub`，长按图书可删除。
  也可以在文件管理器、微信/QQ 等应用中用“其他应用打开”直接把 EPUB 交给听书。
- **EPUB 解析**：支持 EPUB 2（`toc.ncx`）和 EPUB 3（`nav.xhtml`），读取书名、作者、封面和目录，
  正文转换为纯文本段落（跳过脚本、样式、注音等不需要朗读的内容）。
- **中文分句**：按 `。！？；……` 和换行切句，过长的句子再按 `，、` 切开；英文按 `. ! ?` 切句并识别常见缩写和小数；
  引号、括号跟随所属句子。
- **阅读/播放页**：显示当前章节，正在朗读的句子高亮并自动滚动；点击任意句子从该处开始读。
  底部控制条提供播放/暂停、上一句/下一句、上一章/下一章、语速（0.5–3.0 倍）、定时关闭（15–90 分钟或读完本章）和目录抽屉。
- **后台播放**：基于 media3 `MediaSessionService` 的前台服务（`mediaPlayback` 类型），通知栏、锁屏和耳机线控均可控制；
  处理音频焦点（来电、导航播报时暂停，结束后继续）、拔出耳机自动暂停；章节读完自动进入下一章，全书读完停止。
- **进度保存与恢复**：每读完一句即保存“章节 + 句子”位置；App 被系统杀死后重新打开，或通过耳机/系统媒体控件恢复播放时，
  从上次的位置继续。
- **两种语音引擎**（可在设置中切换）：
  1. **离线神经网络语音（默认）**：[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) + 中文模型，在手机本地合成，
     不需要联网。合成在后台线程进行，并提前缓冲后两句，句与句之间没有停顿。
  2. **系统语音**：Android 自带的文字转语音引擎，无需下载，作为兜底；模型未下载或加载失败时自动改用系统语音并提示。
- **界面语言**：中文（默认）和英文。

## 安装

在 [Releases](../../releases) 页面（打 `v*` 标签时自动生成）或 GitHub Actions 的构建产物（`tingshu-debug-apk`）中下载 APK，
在手机上安装即可。需要 Android 8.0（API 26）及以上。

Android 13 及以上首次播放时会请求通知权限，用于显示播放控制和模型下载进度；拒绝也可以朗读，只是看不到通知。

## 下载语音模型

首次使用离线语音前，需要在 App 内下载模型：**书架右上角“设置” → 离线语音模型 → 选择一个模型点“下载”**。

| 模型 | 下载大小 | 说明 |
| --- | --- | --- |
| Kokoro 多语言 v1.1（int8）**默认推荐** | 约 147 MB | 中英混读，100 多种音色，中文自然度高 |
| Matcha 中文（标贝女声）+ HiFiGAN 声码器 | 约 79 MB | 体积最小，速度快，适合低端手机 |
| MeloTTS 中英（VITS） | 约 167 MB | 中英混合，单一女声 |
| Kokoro 多语言 v1.1（完整版） | 约 365 MB | 精度略高，体积大、合成慢 |

- 模型文件来自 sherpa-onnx 的 GitHub Releases（`tts-models` 与 `vocoder-models`），下载后在手机上解压，解压后约占下载大小的 1.3–1.6 倍空间。
- 下载在前台通知中进行，可以离开 App；可以随时“暂停”，之后“继续下载”会从断点续传；下载失败会自动重试。
- Kokoro 有 103 个音色，前 3 个是英文音色，中文书请选 3 号及以后的音色，可在设置中“试听”对比。
- 下载完成后正在播放的内容会自动切换到离线语音。也可以在设置中删除模型释放空间。

## 构建

需要 JDK 17+（推荐 21）和 Android SDK（`platforms;android-37.2`、`build-tools;37.0.0`）。

```bash
# 在 local.properties 中写入 sdk.dir=/path/to/android-sdk，或设置 ANDROID_HOME
./gradlew assembleDebug testDebugUnitTest lint
# APK 位于 app/build/outputs/apk/debug/app-debug.apk
```

sherpa-onnx 的 Android 库（AAR）不在 Maven Central 上，也不提交到仓库：构建时 Gradle 任务 `downloadSherpaOnnx`
会从 GitHub Releases 下载固定版本（当前为 2.0.3）到 `app/libs/` 并校验 SHA-256，版本和校验值写在 `app/build.gradle.kts` 中。

GitHub Actions（`.github/workflows/build.yml`）在每次 push 时构建 debug APK、运行单元测试和 lint，并把 APK 作为构建产物上传；
推送 `v*` 标签时还会把 APK 附加到对应的 Release。

## 技术栈

- Kotlin、Jetpack Compose（Material 3）、单 module `app`，minSdk 26 / targetSdk 35
- androidx.media3（`MediaSessionService` + 自定义 `SimpleBasePlayer`），合成的 PCM 用 `AudioTrack` 流式播放
- Room（书籍、阅读进度）、DataStore（语速、引擎、模型、音色、定时关闭）
- WorkManager（模型下载）、Apache Commons Compress（解压 `.tar.bz2`）
- EPUB 解析：`java.util.zip` + `XmlPullParser` + jsoup

### 代码结构

```
app/src/main/java/com/tingshu/reader/
├── epub/       EPUB 解析（container.xml → OPF → nav/ncx → 章节文本、封面）
├── text/       中文/英文分句
├── data/       Room、DataStore、书籍仓库、阅读进度计算
├── tts/        TtsEngine 接口、系统 TTS、sherpa-onnx 引擎、模型目录/下载/安装
├── playback/   PlaybackService、ReaderPlayer、合成+播放管线（预读缓冲、AudioTrack）
└── ui/         书架、阅读页、设置
```

要增加新的离线模型，只需在 `tts/ModelCatalog.kt` 中添加一项（下载地址、大小、文件布局），下载、解压、校验和引擎配置都由这些字段驱动。

## 测试

单元测试（JVM）位于 `app/src/test`，EPUB 测试样本（含中文的 EPUB 2 和 EPUB 3）在测试代码中生成，不包含二进制文件。
覆盖 EPUB 解析、分句、阅读进度、预读窗口、WAV 解析，以及模型下载的断点续传、解压与校验。

## 许可

离线语音由 sherpa-onnx 提供；各语音模型的版权和许可归其原作者所有，请参阅模型压缩包中的 LICENSE / README。
