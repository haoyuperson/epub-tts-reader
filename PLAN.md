# 听书 (EPUB TTS Reader) — 开发计划

## 目标
一个安卓 App：导入 EPUB 电子书，用自然的中文语音朗读，支持锁屏/后台持续播放。

## 技术选型
- Kotlin + Jetpack Compose (Material 3)，minSdk 26，targetSdk 35，单 module `app`
- 后台播放：前台服务 `MediaSessionService` (androidx.media3)，`foregroundServiceType="mediaPlayback"`，
  通知栏/锁屏/耳机线控（播放、暂停、上一句/下一句、上一章/下一章），音频焦点、拔耳机暂停
- 语音引擎（可插拔接口 `TtsEngine`）：
  1. **离线神经网络语音（默认）**：sherpa-onnx Android 库 + 中文模型，首次使用时在 App 内下载模型
     （从 github.com/k2-fsa/sherpa-onnx releases 的 `tts-models`）。优先 Kokoro 多语言 v1.1（中英混读、多音色），
     备选 matcha-icefall-zh-baker / vits-melo-tts-zh_en（体积小）。合成的 PCM 用 AudioTrack 播放。
  2. **系统 TTS（兜底）**：android.speech.tts.TextToSpeech，无需下载即可用。
- EPUB 解析：自行实现（java.util.zip + XmlPullParser + jsoup），支持 EPUB2/3：
  container.xml → OPF(metadata/manifest/spine) → 目录(nav.xhtml / toc.ncx) → 章节 XHTML 转纯文本段落；封面提取
- 中文分句：按 。！？；…… 及换行切句，过长句子按 ，、 再切；英文按 . ! ? 切；引号/括号收尾处理
- 存储：Room（书籍、阅读进度：章节 index + 句子 index），DataStore（语速、音色、引擎、定时关闭）
- 导入：SAF `ACTION_OPEN_DOCUMENT`，拷贝到 app 私有目录；同时注册 `.epub` 的 VIEW intent-filter

## 界面
1. 书架：封面网格、导入按钮、长按删除、显示进度
2. 播放/阅读页：当前章节文本，正在朗读的句子高亮并自动滚动，点击任意句子从该处开始读；
   底部控制条：播放/暂停、上/下一句、上/下一章、语速(0.5–3.0x)、定时关闭、目录抽屉
3. 设置：引擎选择、音色选择、模型下载管理（进度、删除）、语速默认值
- 界面文字提供中文（默认）和英文两套 strings

## 播放管线
`PlaybackService` 持有一个 `ReaderPlayer`（实现 media3 `SimpleBasePlayer`），内部：
句子队列 → 引擎合成（提前缓冲后 1–2 句以保证句间无停顿）→ AudioTrack 播放 → 句子结束回调更新进度并持久化。
章节读完自动进入下一章；全书读完停止。进程被杀后可从保存的进度恢复。

## 质量
- 单元测试 (JVM)：EPUB 解析（测试资源里用代码生成含中文的 EPUB2 和 EPUB3 小样本）、分句器、进度逻辑
- `./gradlew assembleDebug testDebugUnitTest lint` 必须通过
- GitHub Actions：push 时构建 debug APK 并作为 artifact 上传；打 tag `v*` 时附到 Release
- README（中文）：功能、安装、如何下载语音模型、构建方法

## 里程碑
1. 工程骨架 + Android SDK 安装 + 空 App 可编译
2. EPUB 解析 + 分句 + 单元测试
3. 书架/导入/Room
4. 系统 TTS 引擎 + PlaybackService 后台播放 + 阅读页高亮
5. sherpa-onnx 离线引擎 + 模型下载管理
6. 定时关闭、设置、打磨、CI、README
每个里程碑一次提交。
