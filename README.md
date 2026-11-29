# 听书（EPUB TTS Reader）

一个安卓电子书朗读 App：导入 EPUB、TXT、MOBI / AZW3 电子书，用自然的中文语音朗读，支持锁屏和后台持续播放。

## 功能

- **书架**：封面网格、显示阅读进度；点击右下角“导入”通过系统文件选择器添加 `.epub`、`.txt`、`.mobi`、`.azw`、`.azw3`，
  长按图书可删除。也可以在文件管理器、微信/QQ 等应用中用“其他应用打开”直接把电子书交给听书。
  文件格式根据文件内容（文件头）判断，而不是扩展名或 MIME 类型，所以扩展名不对、或被识别为 `application/octet-stream` 的文件也能导入。
- **EPUB 解析**：支持 EPUB 2（`toc.ncx`）和 EPUB 3（`nav.xhtml`），读取书名、作者、封面和目录，
  正文转换为纯文本段落（跳过脚本、样式、注音等不需要朗读的内容）。
- **TXT 解析**：
  - 自动识别编码：BOM（UTF-8 / UTF-16 / GB18030）、无 BOM 的 UTF-16、严格校验的 UTF-8，
    以及 GBK/GB18030 与 Big5（繁体）——两种编码各解码一段样本，按常用汉字出现的多少判断；都不像中文时按 Windows-1252 处理。
  - 自动分章：识别“第X章/回/卷/节/篇/部/集”（中文数字、大写数字或阿拉伯数字，可带“正文”前缀）、“卷X”、
    序章、楔子、引子、前言、尾声、后记、番外、终章等，以及英文的 Chapter N / Chapter IV / Part N / Prologue / Epilogue。
    开头的目录行（紧接着另一个标题、没有正文的标题）不会被当成章节；第一个标题之前的内容（书名、作者、简介）单独作为一章。
  - 找不到任何章节标题时，按约 6000 字一章在段落之间切分；没有换行的超长段落会在句末切开。
  - 书名取自文件名，`《书名》作者：某某.txt` 这种文件名会同时取出书名和作者。按行流式读取，几 MB 的文件一秒内即可解析完成（在后台线程进行）。
  - 一行一段（中文网络小说常见排版）；英文书常见的“固定宽度折行 + 空行分段”会自动识别并把折行拼回段落。
- **MOBI / AZW / AZW3 解析**（自行实现，不依赖第三方库）：
  - PalmDB → PalmDOC / MOBI / EXTH 头 → 文本记录（去掉尾部附加数据 trailing entries 后解压）→ HTML → 用与 EPUB 相同的方式转换为段落。
  - 支持无压缩、PalmDOC（LZ77）和 HUFF/CDIC 三种压缩；文本编码支持 UTF-8（65001）和 Windows-1252（1252）。
  - 书名取 EXTH 503，其次是 MOBI 头里的完整书名；作者取 EXTH 100；封面取 EXTH 201 指向的图片记录。
  - 分章优先按 `<mbp:pagebreak/>`；没有分页符时按书中目录的 `filepos` 链接，其次按 `<h1>`–`<h3>` 标题，最后按长度切分。
    目录取自书中 HTML 目录页的 `filepos` 链接（优先 `<guide>` 中 `type="toc"` 指向的目录页）。
  - **有 DRM（加密）的书会直接拒绝并提示**，不会尝试解密。从亚马逊购买的 Kindle 书一般都带 DRM，无法导入。
- **中文分句**：按 `。！？；……` 和换行切句，过长的句子再按 `，、` 切开；英文按 `. ! ?` 切句并识别常见缩写和小数；
  引号、括号跟随所属句子。
- **阅读/播放页**：分页显示，左右滑动翻页，翻过章首/章末自动进入上一章/下一章，目录只跳转不打断朗读；
  正在朗读的句子高亮，朗读时自动翻页；点一下句子选中，再点“从这句开始读”即从该句开始；
  浏览到别处时可点“回到朗读处”，暂停状态下直接按播放则从当前页开始读。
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

### 格式限制

- **AZW3 / KF8**：同时包含 MOBI 6 和 KF8 两部分的文件（kindlegen 生成的 `.mobi` / `.azw3` 大多如此）读取其中的 MOBI 6 部分，效果完整。
  **只含 KF8 的文件**（例如 Calibre 转出的 `.azw3`）为尽力支持：按文件内部存储顺序读取正文（普通书籍与阅读顺序一致），
  在书内各 XHTML 文件之间分章，跳过 CSS 等非正文数据；但不解析 KF8 的 NCX 索引，所以目录只来自各章的标题，
  个别排版复杂、片段顺序被打乱的书可能出现段落顺序不对。遇到这种情况建议先用 Calibre 转换为 EPUB。
- **不支持**：Topaz 格式（`.tpz` 及部分旧 `.azw`）、KFX、PDF、带 DRM 的任何文件；MOBI 中的图片、表格、脚注只朗读文字部分。
  MOBI 中除 UTF-8 / Windows-1252 以外的编码按对应的 Windows 代码页尝试解码。
- **TXT**：编码识别基于统计，极短的文件（只有几个字）可能判断错误；章节标题识别基于常见写法，非常规的标题格式会被当作正文，
  此时按长度自动分章。超过 100 MB 的 TXT 文件不予导入。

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
- EPUB 解析：`java.util.zip` + `XmlPullParser` + jsoup；TXT 编码识别和 MOBI 解析均为自行实现

### 代码结构

```
app/src/main/java/com/tingshu/reader/
├── book/       格式识别与分派（BookParser）、TXT 编码识别与分章（txt/）、MOBI/AZW3 解析（mobi/）
├── epub/       EPUB 解析（container.xml → OPF → nav/ncx → 章节文本、封面）、各格式共用的图书模型
├── text/       中文/英文分句
├── data/       Room、DataStore、书籍仓库、阅读进度计算
├── tts/        TtsEngine 接口、系统 TTS、sherpa-onnx 引擎、模型目录/下载/安装
├── playback/   PlaybackService、ReaderPlayer、合成+播放管线（预读缓冲、AudioTrack）
└── ui/         书架、阅读页、设置
```

要增加新的离线模型，只需在 `tts/ModelCatalog.kt` 中添加一项（下载地址、大小、文件布局），下载、解压、校验和引擎配置都由这些字段驱动。

## 测试

单元测试（JVM）位于 `app/src/test`，所有测试样本都在测试代码中生成，不包含二进制文件：
含中文的 EPUB 2 和 EPUB 3；UTF-8（有/无 BOM）、GBK、GB18030、Big5、UTF-16（有/无 BOM）编码的 TXT；
由测试辅助类 `MobiFixtures` 写出的 MOBI 文件（无压缩、PalmDOC 压缩、HUFF/CDIC 压缩，带 EXTH 书名/作者/封面、分页符分章、
filepos 目录、尾部附加数据、Windows-1252 编码、仅 KF8，以及带 DRM 标志的文件）。
覆盖 EPUB / TXT / MOBI 解析与格式识别、分句、阅读进度、预读窗口、WAV 解析，以及模型下载的断点续传、解压与校验。

## 许可

离线语音由 sherpa-onnx 提供；各语音模型的版权和许可归其原作者所有，请参阅模型压缩包中的 LICENSE / README。
