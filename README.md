# Echo Studio

Echo Studio 是报告的只读效果浏览器。总览展示整期的典型效果，静态封面和动态封面可分别打开。正文打开后自动播放入场动画，可点「重播」。同一页面的变体会一起出现。修改源码或素材后，Studio 自动增量构建和刷新。

## 启动

使用 JDK 25。在相邻的 `SPW Echo` 和 `SPW Echo Reports` 工作树中，把 `$period` 设为 `YYYY-MM` 或 `YYYY` 期号，再从报告工作树运行：

```powershell
& '../SPW Echo/gradlew.bat' -p . installDist
& './build/report-preview/install/echo-studio/bin/echo-studio.bat' $period
```

窗口始终查看启动时指定的期号。可加 `--page cover`、`--page motion` 或正文页序号直达一页。macOS 和 Linux 使用 `../SPW Echo/gradlew` 和同目录的 `echo-studio`。启动器可用 `--root` 和 `--plugin` 指定两个工作树。已有依赖时可用 `--offline`。

## 定义预览效果

- 编辑素材位于 `editions/month/YYYY-MM/` 或 `editions/year/YYYY/`，包含 `edition.properties` 和 9:16 的 `cover.webp`。
- 当期统计和正文放在 `programs/<期号>/src/main/`，代码动效放在 `src/cover/`。用 Java 服务文件注册 `ReportProgram` 和可选的 `ReportCoverMotion`。帧图动效可在 `edition.properties` 中声明 `motion.frames`、`motion.columns` 和 `motion.frameMillis`。
- 在 `src/preview/` 中实现并注册可选的 `ReportPreview`。用 `typical()` 提供典型数据，用 `variants()` 为指定的一组正文页提供额外输入。预览可使用原始事件、当期统计字节和 `ReportArtwork`，可按需从普通资源文件读取图片或其他样本。报告页序号从 1 开始。
- Studio 调用当期正式的 `calculate()`、`pages()` 和 Compose 页面。预览数据和服务单独放入 `preview.jar`。报告正文编写方式见 [通用示例](example/src/main)。

## 命令行

设 `$period` 为要查看的期号。

```powershell
$studio = './build/report-preview/install/echo-studio/bin/echo-studio.bat'
& $studio build $period
& $studio stats $period --out ./build/result.bin
& $studio render $period --out ./build/screens
& $studio render $period --page 2 --variants --out ./build/variants
& $studio render $period --page motion --time 2500 --size 540x960 --out ./build/frame
```

`stats --history` 可从只读的 `.echo` 周文件或目录统计。 `render --zip` 直接加载最终发行 ZIP。尺寸默认 540×960。 `--time` 使用毫秒，普通正文默认导出完成态，动态封面默认导出 2500 毫秒的帧。动画的离屏时间由 Compose 帧时钟驱动。

## 打包与发行

先构建，再用 `package.py` 生成候选 ZIP。封面预发行加 `--cover`，完整报告省略该参数。脚本从构建归档中选取发行文件。候选包默认写入 `build/studio-workspace/staged`。

```powershell
python package.py $period v1 --cover --output ./build/candidate.zip
& $studio verify $period --zip ./build/candidate.zip --out ./build/verified.txt
python package.py $period v1 --cover --register ./build/candidate.zip --verified ./build/verified.txt
```

`verify` 用正式读取器加载候选 ZIP、执行其统计程序并渲染页面，生成绑定该 ZIP 内容的验证记录。人工确认效果后再执行登记。登记直接使用原 ZIP，保留旧版本，更新并签名本地发行索引。签名需 OpenSSL 和发行密钥，可用 `--key` 指定。手动更新 `index.tsv` 后，运行 `python sign_index.py` 重签。登记后的 ZIP 和两份索引应一起提交。
