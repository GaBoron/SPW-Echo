# Echo 报告资源

本分支维护收藏报告的编辑素材和发行版本。插件通过 `index.tsv` 发现新期号并按需下载对应 ZIP。

- `editions/month/YYYY-MM/` 和 `editions/year/YYYY/` 放置正在编辑的资源。
- 每期需要 UTF-8 编码的 `edition.properties` 和 9:16 的 `cover.webp`，建议分辨率为 540 × 960。
- `motion.webp` 是横向从左到右、再换行排列的透明帧图。每帧为 9:16，叠加在同一张静态封面上。
- 正文和统计代码编译为 `program.jar`，放在当期目录根部。代码专用的字体、图片等资源可以随 JAR 放在类路径上。

```properties
schema=1
cover.title=26Dec
motion.frames=24
motion.columns=4
motion.frameMillis=300
```

## 编译最小示例

在插件分支运行 `./gradlew reportSdkJar` 生成 SDK。用同一份 Gradle Wrapper 编译本分支的 [example](example)。

```sh
./gradlew -p /path/to/reports/example jar -PechoReportSdk=/absolute/path/to/spw-echo-report-sdk-0.1.0.jar
```

将示例的 `build/libs/program.jar` 放入要发行的期号目录。示例只用于演示 API。正式期号可各自维护 Kotlin 或 Java 源码和构建配置。

- 实现一个带公开无参构造器的 `ReportProgram`，在 `META-INF/services/dev.gaboron.echo.reportapi.ReportProgram` 中填写实现类的全名。示例按 JDK 25 和插件使用的 Kotlin、Compose 版本编译。SDK 和宿主提供的 Compose 依赖使用 `compileOnly`。
- `calculate(input)` 在后台读取结算时已提交的全部周记录。按需要用 `input.start()`、`input.end()` 和 `input.calendarZone()` 划定范围。事件以周文件和追加顺序读出，可能跨期、乱序或重复。字段对应插件分支的 `docs/echo-format.md` 和 `docs/echo-events.md`。坏帧通知只有周文件名、偏移和原因。
- 返回的 `ByteArray` 由当期程序自行定义，Echo 将它和资源版本一起保存。`pages(result)` 在打开收藏品时根据已保存的结果创建页面，按返回顺序进入现有翻页器。每个 `ReportPage` 提供一个 Compose 内容，Echo 负责封面、翻页和正文入场。
- 旧发行包中的文字和图片配置仍可读取。没有 `program.jar` 的封面包仍可收藏。

## 发行

完成设计后运行 `python package.py 2026-12 v2`。脚本会生成不可覆盖的版本 ZIP，并把 SHA-256 写入索引。默认次月或次年首日解锁。需要延后时传入第三个参数，使用不带时区的 ISO 本地时间。将新资源包和更新后的索引放在同一次提交中。保留旧版本 ZIP，供已经结算但尚未下载完毕的收藏使用。
