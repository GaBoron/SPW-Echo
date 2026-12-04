# Echo 收藏报告发行

月报与年报使用同一个 Echo 仓库。每期用独立目录保留封面、正文和版权说明，发行后继续使用原有期号。收藏首页按期号选择封面与正文，同一月份与年份的报告可同时发行。

## 目录

```text
src/main/kotlin/dev/gaboron/echo/reports/
  ReportEditionDesign.kt
  editions/
    month/y2026m12/DecemberPages.kt
    year/y2026/AnnualPages.kt
src/main/resources/dev/gaboron/echo/reports/
  editions.tsv
  editions/
    month/2026-12/
      edition.properties
      cover.webp
    year/2026/
      edition.properties
      cover.webp
```

每期的资源目录保存 UTF-8 编码的 `edition.properties`、540 × 960 的 `cover.webp`，以及可选的正文素材和版权说明。Echo 按期号加载对应资源，并统一裁切 9:16 圆角。Kotlin 正文文件路径是示例，可以在同一期目录继续添加页面。预览使用合成数据，真实听歌记录和用户报告只保存在用户的本机数据目录。

## 封面与正文

```properties
schema=1
cover.title=26Dec
# 正文完成后填写渲染类的完整名称
# pages.renderer=dev.gaboron.echo.reports.editions.month.y2026m12.DecemberPages
```

`cover.title` 用于封面图片加载时的文字回退。封面始终是第一张卡片。需要正文时，在当期配置中填写 `pages.renderer`，并实现带公开无参构造函数的 `ReportEditionPages`。它接收该期的 `ListeningReport` 快照，按展示顺序返回 Compose 页面。添加期号和页面的入口都在当期配置里。

## 登记与发行

1. 确定要讲的内容。现有 `ListeningReport` 提供期号、起止日期、日历时区、生成时间、可验证收听时长、播放器活动时长、播放开始次数、活跃天数、收听曲目数和损坏批次数。需要新指标时，在发行前补齐计算和验证。
2. 把封面和正文放入当期目录并填写配置。用无记录、部分数据、长文案和正常数据检查版式。
3. 在发行目录 `editions.tsv` 添加一期，用户就能在该统计周期看到锁定封面。月报用 `YYYY-MM`，年报用 `YYYY`。默认解锁时间是下月或下一年的 1 日 00:00。要推迟解锁，在期号后加一个 Tab 和 ISO 本地时间，例如 `2026-12` 加 Tab 再加 `2027-01-03T09:00`。
4. 将发行目录和设计一起打入 `.spmod`。希望按时在本地亮起 `NEW` 时，需在预定时间前安装包含该期的安装包。截止后才收到安装包的用户会在下一次启用 Echo 时补算。

## 本地行为

- 统计窗口和发行时间使用 Echo 首次运行时保存的日历时区。播放持续跨过边界时，后台会等几秒收齐位置样本，再按实际采样边界裁分时长。
- 月报需要当月累计收听至少 1 小时，年报需要当年累计收听至少 12 小时。达标封面在周期结束后解锁，档案保存成功时显示 `NEW`。未达标的期号结算后永久隐藏。关闭 SPW 或停用插件期间错过发行时间，会在下一次运行时根据已有记录结算。
- 打开收藏首页即确认当前可见的新报告，本机保存每期阅读状态。到期生成只在本机运行。若以后需要在线分发新的设计资源，应另行设计目录更新与本地缓存。
- 已生成的报告是结算时的快照。导入的历史可用于尚未结算的期号。已收藏的期号和统计快照继续保留。设计资源随插件包发行，更新时保留已发行期号的资源。
