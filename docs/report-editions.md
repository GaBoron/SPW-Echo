# Echo 收藏报告

插件从同一仓库的 `reports` 分支读取发行索引和资源包。发布新期号可以独立于插件更新。素材和编包说明维护在该分支的 README。

下载公开报告无需登录 GitHub。GitHub 连接不稳定时，可在 SPW 的 Echo 插件配置中填写「收藏报告下载镜像」，填写可信发布者提供的 HTTPS 资源目录地址。该目录须提供 `index.tsv` 及其对应的资源包，目录结构与发行分支一致。Echo 会加载目录登记的报告程序，请只使用您信任的发布者提供的镜像。

## 解锁与离线阅读

- 月报累计收听 1 小时获得静态封面，15 小时获得动态封面。年报对应 12 小时和 180 小时。统计窗口使用首次运行时保存的日历时区。跨期时，Echo 等待一条可能跨过边界的播放位置样本，再按采样时间分配收听时长。
- 收藏解锁以 Echo 实际记录的播放区间结算。首次启用和重新打开时补录的宿主历史可用于报告统计，历史期号的收藏资格仍按原有播放区间判定。
- 封面预发行后，当期期号会在收藏页显示封面和达标进度。周期结束时固定各周文件的已提交范围及已达到的最高收藏档位。低于最低门槛的期号永久隐藏，达到门槛的期号等待正式发行。
- 正式发行时，Echo 校验完整资源包并使用期末快照计算正文。成功后将统计结果保存到本机、完成入藏，侧栏显示 `NEW`。暂时无法完成的期号会继续等待。静态与动态封面共用期号和正文。封面离开视口、离开收藏页或切到正文时暂停播放。
- 关闭 SPW 或停用插件期间错过结算时，Echo 在下次运行时补算并保存快照。快照保存后追加或导入的事件不会加入该期统计。索引更新后，已入藏的资源和数据仍可离线查看。
- 早期生成的报告保留原有静态档位。首次成功下载该期素材时会记录对应版本。素材到达前可以查看已有的统计摘要。
- 打开收藏页时，Echo 检查资源更新。新版能读取已保存的统计时，收藏会切换到新版资源，原统计保持有效。正在使用的旧版文件会在后续更新检查时回收。若本机缺少可用的正文资源，可以查看统计摘要。

## 维护与备份

`reports` 分支的 `index.tsv` 分别登记 `#cover` 预发行封面和正式报告，也可以用 `#period` 先登记期号，让 Echo 在素材就绪前按期结算。两类资源各有版本及 SHA-256。封面包包含 `edition.properties` 和 `cover.webp`，可选择附带动态封面程序 `cover.jar`，或提供 `motion.webp` 及帧参数。正式资源还包含 `program.jar`，可以指定发行时间，默认从周期结束并完成结算后开始发行。

收听周文件、`reports` 目录的报告档案、`cache/report-resources` 目录的资源版本均保存在本机。迁移已收藏报告时应同时复制档案和资源目录。旧版资源目录会在更新后迁入 `cache`。

使用个人图片的报告可实现 `ReportArtworkProgram`。缩图随期号保存在 `reports` 下的 `<期号>.artwork` 目录。自备艺人肖像可放在 Echo 数据目录的 `artist-portraits` 中，以 MusicBrainz 艺人标识或完整艺人署名命名为 `.jpg`。Echo 默认用网易云音乐补全缺少的头像，可在 SPW 的 Echo 插件配置修改来源或关闭联网。离线时可继续读已保存的缩图，公开肖像的来源文件也保存在该目录。报告程序应处理缺图。

## 编写报告

运行 `./gradlew reportSdkJar` 生成 `build/libs/spw-echo-report-sdk-x.y.z.jar`，其中 `x.y.z` 为当前项目版本。在 `reports` 分支的 `example/` 可以编译最小示例，具体命令见该分支的 README。

1. 用 Kotlin 或 Java 实现 `dev.gaboron.echo.reportapi.ReportProgram`。通过标准 Java 服务发现注册一个公开、具有无参构造器的实现类。在 JAR 中放置 `META-INF/services/dev.gaboron.echo.reportapi.ReportProgram`，文件内容为实现类全名。用当前插件兼容的 Kotlin、Compose 和 JVM 版本编译，宿主依赖使用编译时引用。
2. 在 `calculate(ReportInput)` 中调用 `readStatisticsEvents` 读取用于时长、收听次数和排名的事件。Echo 优先使用能对应的宿主收听总时长，缺少宿主记录时使用自己的播放区间。宿主时长按开始时间归入日期与小时。播放轨迹、命令和原始事件由 `readEvents` 提供。事件字段见 [事件定义](echo-events.md)，时间、编号和存储语义见 [文件规范](echo-format.md)。
3. 返回自定义的 `ByteArray` 统计结果。Echo 在入藏前将结果与资源版本写入报告档案。打开收藏时，`pages(result)` 在后台根据档案生成页面列表，`ReportPage.Content()` 用 Compose 绘制正文。页面顺序由列表决定。自定义入场动画应在 `LocalReportPageEntrance.current` 为 `false` 时直接呈现完成态。
4. 将 `program.jar` 放在对应期号的编辑目录根部，随封面一起打包。代码用到的资源可随 JAR 发行。JAR 共享插件和宿主的 Compose 运行时，额外的报告实现类与资源随当期 JAR 自带。

Echo 按发行索引校验 ZIP，再加载其中的程序。JAR 不应声明额外的清单 `Class-Path`。计算失败的期号保持待发行，可重新尝试。更新已发行期号时，`pages(result)` 应兼容此前发行版本保存的结果，因为入藏时计算的统计会直接传给新版。

## 本地开发包

`./gradlew pluginUnlocked` 将全解锁预览包写入 `build/development`。正式发行使用 `./gradlew plugin` 输出至 `build/libs` 的普通包。

切换已安装的本地 Echo 时，在该模组条目中选择更新并打开对应的 `.spmod`。如果 Windows 提示无法把旧安装移到 `previous`，请完全退出 SPW，把 `workshop/plugins` 中的旧 Echo 包和同名解包目录移到备份位置，再启动 SPW 导入新包。Echo 的收听历史和收藏位于独立的 `%LOCALAPPDATA%\SPW Echo` 数据目录。
