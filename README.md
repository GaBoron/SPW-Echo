# Echo 报告资源

本分支维护收藏报告的编辑素材、开发预览和发行版本。`index.tsv` 分别登记预发行封面和正式报告，插件按需下载对应 ZIP。

- `editions/month/YYYY-MM/` 和 `editions/year/YYYY/` 放置正在编辑的资源。
- 每期需要 UTF-8 编码的 `edition.properties` 和 9:16 的 `cover.webp`，建议分辨率为 540 × 960。
- 代码绘制的动态封面使用 `cover.jar`，由对应期号的 `programs/<期号>/src/cover/` 提供源码。
- 使用透明帧图时，在 `edition.properties` 设置 `motion.frames`、`motion.columns` 和 `motion.frameMillis`。`motion.webp` 的 9:16 帧从左到右排列，再换行。每期可选一种封面动画。
- 正文和统计代码编译为 `program.jar`，放在当期目录根部。代码专用的字体、图片等资源可以随 JAR 放在类路径上。

```properties
schema=1
cover.title=封面标题
```

## 本地预览

使用 JDK 25。首次设置时，在插件 `main` 工作目录旁创建 `reports` 工作树，再进入报告目录运行预览。

```powershell
git worktree add '../SPW Echo Reports' reports
Set-Location '../SPW Echo Reports'
& '../SPW Echo/gradlew.bat' -p . run
```

默认从相邻的 `SPW Echo` 目录读取插件源码。插件目录使用其他位置或名称时，调用该目录里的 Gradle Wrapper 并用 `-PechoPluginDir` 指定源码路径。macOS 和 Linux 在报告目录运行 `'../SPW Echo/gradlew' -p . run`。

默认选择编辑目录中按期号排序最新的报告和模拟记录。用 `-PpreviewPeriod` 指定期号，格式为 `YYYY-MM` 或 `YYYY`。打开窗口后可切换静态封面、动态封面和 Compose 正文。正文支持翻页和重新统计。动态封面在窗口有焦点时播放，可用 `-PpreviewFace=motion` 直接打开。

以下示例中的变量分别代表年报期号、月报期号、周记录文件和已有的正文程序路径。

```powershell
# 以 Echo 本地记录目录预览年报
& '../SPW Echo/gradlew.bat' -p . run "-PpreviewPeriod=$year" "-PpreviewEcho=$env:LOCALAPPDATA/SPW Echo"

# 从单个周文件计算月报并预览已有的程序 JAR
& '../SPW Echo/gradlew.bat' -p . run "-PpreviewPeriod=$month" `
    "-PpreviewEcho=$weekFile" "-PpreviewProgram=$programJar"
```

`previewEcho` 接受周记录目录或保留 `YYYY-MM-DD.echo` 文件名的单个文件。预览以只读方式打开记录，并沿用记录旁 `calendar-zone` 中的时区。备份缺少该文件时使用系统时区，也可以用 `-PpreviewZone=Asia/Shanghai` 明确指定统计时区。

用 `-PpreviewPictures` 指定本地样图目录。曲目图片放在 `tracks/<曲目标识>.jpg`，文件名省略 `spw:`。艺人画像放在 `artists/<MusicBrainz 艺人标识>.jpg`，没有标识时用艺人署名命名。预览只从该目录读取图片。可组合 `-PpreviewFace=body` 和 `-PpreviewPage` 打开指定正文页，页号从 1 开始。

编写动态封面时，在 `programs/<期号>/src/cover/` 的 `kotlin/` 中实现 `ReportCoverMotion`，并在 `resources/META-INF/services/dev.gaboron.echo.reportapi.ReportCoverMotion` 注册一个公开无参实现。`Overlay()` 返回叠加在静态封面上的 Compose 绘制修饰符。预览会编译当期源码，也可读取当期素材目录内已有的 `cover.jar`。

窗口的「数据」菜单提供典型记录、单次播放和空记录。用 `-PpreviewCases=D:/EchoCases` 可以添加自定义场景。`EchoCases` 下每个直接子目录是一组周记录，子目录名用作场景名。切换数据后重新统计并保留当前页序号。若新结果页数较少，显示可用的最后一页。

开发当期正文时，可把 [example](example/src/main) 的 `src/main` 内容复制到 `programs/<期号>/src/main/`。在 `kotlin/` 或 `java/` 编写代码，把服务注册文件和正文资源放在 `resources/`。每次启动时，预览优先使用 `-PpreviewProgram` 指定的 JAR，其次编译当期源码，再尝试当期素材目录内的 `program.jar`。未提供当期程序时，窗口会显示「示例正文」。修改代码或素材后，关闭窗口并重跑同一条命令。源码编译产物为 `build/report-preview/preview-program/libs/program.jar`。

### 调节本页统计参数

在正文预览的「本页统计参数」修改数值并应用。示例第一页可调节听歌时长，第二页可分别调节各艺人的收听时长。预览用修改后的结果重新生成当前 Compose 页面。「恢复计算值」还原该场景的计算结果。重新统计或切换场景会重新计算。

在当期 `programs/<期号>/src/preview/` 中编写 `ReportPreviewControls`，并在 `resources/META-INF/services/dev.gaboron.echo.previewapi.ReportPreviewControls` 注册其公开无参实现。参考 [示例参数](example/src/preview/kotlin/example/echo/ExamplePreviewControls.kt)。实现按从零开始的页序号提供数值、单位和更新函数。更新函数用当期的序列化方式返回修改后的统计结果，`ReportProgram.pages` 继续负责生成正文。

参数界面和 `preview-controls.jar` 只供本地预览使用。已有程序 JAR 可通过 `-PpreviewControls` 配套加载独立的预览参数 JAR。发行时只将 `program.jar` 放入当期素材目录。

## 正文程序

单独编译示例或自定义项目时，先在插件工作目录运行 `./gradlew reportSdkJar` 生成 SDK，再用同一份 Wrapper 编译报告项目。

```sh
./gradlew -p /path/to/reports/example jar -PechoReportSdk=/absolute/path/to/spw-echo-report-sdk-0.1.0.jar
```

将示例的 `build/libs/program.jar` 放入要发行的期号目录。示例只用于演示 API。正式期号可各自维护 Kotlin 或 Java 源码和构建配置。

- 实现一个带公开无参构造器的 `ReportProgram`，在 `META-INF/services/dev.gaboron.echo.reportapi.ReportProgram` 中填写实现类的全名。示例按 JDK 25 和插件使用的 Kotlin、Compose 版本编译。SDK 和宿主提供的 Compose 依赖使用 `compileOnly`。
- `calculate(input)` 在后台读取结算时已提交的全部周记录。按需要用 `input.start()`、`input.end()` 和 `input.calendarZone()` 划定范围。事件以周文件和追加顺序读出，可能跨期、乱序或重复。字段对应插件分支的 `docs/echo-format.md` 和 `docs/echo-events.md`。坏帧通知只有周文件名、偏移和原因。
- 返回的 `ByteArray` 由当期程序自行定义，Echo 将它和资源版本一起保存。`pages(result)` 在打开收藏品时根据已保存的结果创建页面，按返回顺序进入现有翻页器。每个 `ReportPage` 提供一个 Compose 内容，Echo 负责封面、翻页和正文入场。
- 旧发行包中的文字和图片配置仍可读取。封面预发行用于展示素材和达标进度。

## 发行

如果周期结束前封面仍在制作，可以先在索引添加一行 `#period<TAB><期号>`，其中 `<TAB>` 为实际制表符。这样 Echo 可以按期结算已经登记的报告。

代码绘制的封面可以用 `previewCoverJar` 编译，将 `build/report-preview/preview/<期号>/cover.jar` 放入当期素材目录。封面完成后运行 `python package.py <期号> <封面版本> --cover`。脚本打包封面配置与所用素材，输出到 `covers/`，并更新索引中的 `#cover` 行。

正文和统计程序完成后，将 `program.jar` 放入当期素材目录，再运行 `python package.py <期号> <报告版本>`。正式资源输出到 `releases/` 并更新正式发行行。默认次月或次年结算后可入藏。需要延后发行时，可在版本后传入格式为 `YYYY-MM-DDTHH:mm` 的本地时间。

封面与正式报告独立编号。每次修改 `index.tsv` 后，使用 OpenSSL 和现有的发行签名密钥运行 `python sign_index.py`，生成 CDN 所用的 `index.signed`。脚本默认读取 Windows 本机的发行密钥，也可通过 `--key` 指定密钥路径。将新 ZIP 和两份索引放在同一次提交中，并保留旧版本 ZIP，供既有收藏下载和恢复。通过 jsDelivr 分发时，单个 ZIP 应小于 20 MB。 [jsDelivr 文件限制](https://github.com/jsdelivr/jsdelivr#restrictions)
