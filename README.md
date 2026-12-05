# Echo Studio

Echo Studio 是 Echo 报告的桌面创作工具和命令行。它加载每期真实的统计程序、Compose 正文和动态封面。使用 Studio 可以提前设计未来期号，检查真实渲染并验证待发行资源。

## 启动

使用 JDK 25。在 `SPW Echo` 旁打开 `reports` 工作树，在报告目录执行：

```powershell
& '../SPW Echo/gradlew.bat' -p . installDist
& './build/report-preview/install/echo-studio/bin/echo-studio.bat'
```

macOS 和 Linux 使用 `../SPW Echo/gradlew` 和同目录中的 `echo-studio`。插件源码目录不在默认位置时，构建可用 `-PechoPluginDir` 指定，启动时用 `--plugin` 指定。启动目录应为报告工作树，也可传入 `--root`。已有依赖时，给 Studio 传 `--offline` 可使构建使用 Gradle 缓存。

Studio 从相邻工作树编译所需的报告接口、读取器和渲染依赖。单期源码、素材和预览代码的修改会自动触发增量构建。可以在窗口中手动重建，并查看构建、统计和渲染错误。

工作状态、已保存场景、图片、截图、版本快照及候选 ZIP 默认保存在 `build/studio-workspace`。用 `--workspace` 或环境变量 `ECHO_STUDIO_HOME` 指定其他目录。

## 场景与预览

在「数据」选内置模拟场景，或输入本机周记录目录、`YYYY-MM-DD.echo` 文件路径。真实记录以只读方式打开。填入映射起始日时，Studio 将该日对应到报告周期首日，同步移动播放相关时间。读取原始事件后可修改 JSON 并重新统计。已有统计结果可以直接导入或导出，期号提供编辑器时也可编辑其 JSON 表示。两个入口分别调用正式的 `calculate()` 和 `pages()`。

在「图片」选择本地图片模式、全部有图、部分缺图或无图。可给报告实际请求的曲目和艺人设置图片，也可读取既有素材目录。目录使用 `tracks/<曲目标识>.jpg` 和 `artists/<艺人标识或署名>.jpg`，曲目标识省略 `spw:`。自定义素材可随场景保存和导出。

「单页」用于精查，「总览」展示完成态，「场景对照」和「版本对照」显示同一页面在不同输入或版本下的效果。版本对照可选已有 ZIP，也可使用本次会话上一次构建。对于二进制结果格式发生变化的版本，请使用原始事件重新统计。画稿尺寸独立于窗口缩放。时间轴支持暂停、重播、变速、定位和完成态。采用 Compose 帧时钟的动画可离屏逐帧呈现。

「验收」可导出页面、场景和指定动画帧，以截图标记人工验收，并比较变化。对照截图由修改前、修改后和变化像素组成。

## 命令行

以下命令在报告目录执行，可把 `$period` 设为项目中的任一期号。

```powershell
$studio = './build/report-preview/install/echo-studio/bin/echo-studio.bat'
& $studio list editions
& $studio list pages --period $period
& $studio list scenes --period $period
& $studio scene new review --sample random --seed 42
& $studio scene events review --period $period --out ./build/events.json
& $studio scene update review --events ./build/events.json
& $studio stats --period $period --scene review --out ./build/result.bin
& $studio render --period $period --scene review --page all --out ./build/screenshots
& $studio render --period $period --scene review --page motion --time 2500 --size 540x960 --out ./build/animation
& $studio compare --period $period --against $previousZip --scene review --out ./build/diff
```

`scene read|copy|import|export|reset` 管理可复用场景。`scene new|update` 还可用 `--history`、`--map-from`、`--result`、`--pictures`、`--picture-mode`、`--picture-key` 和 `--picture`。用 `--scene-file` 直接选择导出的场景。批量渲染可指定逗号分隔的场景名，或用 `--scene all`。用 `--page branch` 导出期号标注的相关页面。用 `--zip` 加载最终 ZIP，也可传入 Studio 保存的构建快照目录。`baseline mark|check --id NAME` 在固定尺寸和动画状态下标记基准并生成变化报告。错误写入 stderr，命令失败返回非零状态。

## 编写报告

编辑素材放在 `editions/month/YYYY-MM/` 或 `editions/year/YYYY/`，包含 UTF-8 编码的 `edition.properties`、9:16 的 `cover.webp` 及所需素材。代码动效放在 `programs/<期号>/src/cover/`，正文和统计在 `src/main/`，Studio 专用代码在 `src/preview/`。源码的 `kotlin/`、`java/` 和 `resources/` 各自存放对应内容。用标准 Java 服务文件注册 `ReportProgram` 和可选的 `ReportCoverMotion`。也可以通过 `motion.frames`、`motion.columns` 和 `motion.frameMillis` 使用 `motion.webp` 帧图。

可选的 `ReportPreviewControls` 在预览 JAR 内单独注册。实现 `editor(pageIndex, result)` 返回报告自定义的 JSON 表示和写回函数。JSON 可包含数值、字符串、布尔值、列表和嵌套对象，发行版的结果字节格式由报告自行决定。已有数值编辑器可继续实现 `numbers()`。用 `scenarios()` 定义报告专属分支、对应页、原始事件或结果调整函数。使用 Compose 帧时钟可让 Studio 控制时间，支持可控随机性的动画可选读 `CoroutineName` 中的 `echo-studio-seed:<seed>`。

如需专用表单或交互，可另实现 `customEditor()` 提供 Compose 编辑界面，并保留 `editor()` 供 CLI 使用。

查看 [通用示例](example/src/main) 和 [预览接口示例](example/src/preview)。正式发行 JAR 的编译依赖可从相邻插件工作树读取，也可使用现成 SDK 构建独立项目。

## 发行

在「发行」填版本和包类型，生成候选 ZIP。使用「预览 ZIP」查看候选包，用「验证内容」运行最终包里的统计和真实渲染。候选包通过后，人工确认验收，再选择「更新发行索引」。

```powershell
& $studio bundle stage --period $period --version v1 --kind cover
& $studio bundle validate --period $period --version v1 --kind cover
& $studio bundle approve --period $period --version v1 --kind cover --confirm
& $studio bundle register --period $period --version v1 --kind cover --confirm
```

完整报告使用 `--kind report`，验证时用 `--scene` 选择覆盖范围，可在登记时传入本地 ISO 日期时间 `--release`。发行使用验收过的原 ZIP，原有版本继续保留。登记由 `package.py` 更新 `index.tsv`，并复用 `sign_index.py` 生成 `index.signed`。需要 OpenSSL 和本机发行密钥，也可用 `--key` 指定密钥路径。手动改动 `index.tsv` 后用 `python sign_index.py` 重签。将 ZIP 和两份索引放在同一次提交中。通过 jsDelivr 分发时，单个 ZIP 应小于 20 MB。 [jsDelivr 文件限制](https://github.com/jsdelivr/jsdelivr#restrictions)
