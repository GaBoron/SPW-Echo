# Echo 报告资源

本分支维护收藏报告的编辑素材和发行版本。插件通过 `index.tsv` 发现新期号并按需下载对应 ZIP。

- `editions/month/YYYY-MM/` 和 `editions/year/YYYY/` 放置正在编辑的资源。
- 每期需要 UTF-8 编码的 `edition.properties` 和 9:16 的 `cover.webp`，建议分辨率为 540 × 960。
- `motion.webp` 是横向从左到右、再换行排列的透明帧图。每帧为 9:16，叠加在同一张静态封面上。
- 正文依序使用 `page.1`、`page.2` 等配置。图片放在 `pages/` 下。

```properties
schema=1
cover.title=26Dec
motion.frames=24
motion.columns=4
motion.frameMillis=300
pages.count=1
page.1.title=这个月
page.1.text=你听了 {listeningMinutes} 分钟，遇见了 {tracksHeard} 首歌。
page.1.image=pages/december.webp
```

正文素材和文案可以各自省略。支持的占位符包括 `{period}`、`{listeningMinutes}`、`{activeDays}`、`{tracksHeard}` 和 `{playsStarted}`。

完成设计后运行 `python package.py 2026-12 v2`。脚本会生成不可覆盖的版本 ZIP，并把 SHA-256 写入索引。默认次月或次年首日解锁。需要延后时传入第三个参数，使用不带时区的 ISO 本地时间。将新资源包和更新后的索引放在同一次提交中。保留旧版本 ZIP，供已经结算但尚未下载完毕的收藏使用。
