# Echo for SPW

Echo 是 SPW 1.20.0 的本地听歌记录插件，提供报告收藏首页、采集、周文件和命令行查询。Echo 独立运行，曲库、当前歌曲详情与内嵌封面指纹需要 SPW 授予音乐库读取权限。

[采集与兼容性](docs/backend.md) · [.echo 文件格式](docs/echo-format.md) · [事件定义](docs/echo-events.md) · [收藏报告发行](docs/report-editions.md) · [隐私说明](PRIVACY.md)

## 构建与安装

使用 JDK 25，在 Git Bash 中运行 `./gradlew test plugin cliJar`。在 SPW 创意工坊本地导入 `build/libs/spw-echo-0.1.0.spmod` 并启用。开始和停止时间对应 Echo 的采集会话，启用时处于播放中的歌曲可从当前状态开始记录。

授予 SPW 的类转换权限后，主侧栏的「设置」下方会出现「Echo」。首次打开时会显示隐私条款。点击「我已阅读，继续」可进入报告首页，阅读确认保存在本机。选择「稍后阅读」会在下次打开时再次显示条款。

报告首页分为「月度报告」和「年度报告」。已发行期数到期后会在本机生成，有播放记录且生成成功的报告会进入收藏区。侧栏出现 `NEW` 时，打开 Echo 即可确认新报告。右下角显示当前采集状态。

## 查询与维护

Windows 默认数据目录是 `%LOCALAPPDATA%\SPW Echo`。命令行也支持通过 `--data DIRECTORY` 指定其他数据目录，例如用于检查备份。以北京时间 2026 年 12 月为例，起止时间换算成 UTC 后可导出原始事件。

```bash
java -jar build/libs/spw-echo-cli-0.1.0.jar export 2026-11-30T16:00:00Z 2026-12-31T16:00:00Z december.ndjson
```

| 命令 | 用途 |
| --- | --- |
| `query FROM TO` | 读取半开时间范围，包含与范围重叠的完整区间 |
| `export FROM TO FILE` | 导出 UTF-8 NDJSON，目标须为新文件 |
| `pause` / `resume` | 写入采集偏好，运行中的 Echo 通常在约两秒内采纳 |
| `backup DIRECTORY` | 把可完整验证的周记录备份到新目录。停用 Echo 后备份可涵盖最后一批记录 |
| `import DIRECTORY` | 导入 Echo 周文件，按原始事件 ID 去重，保留导入批次记录 |
| `delete-week YYYY-MM-DD` | 将指定星期一对应的整个周文件移到回收站 |
| `identity KIND SUBJECT TARGET` | 确认实体之间的关系，保留历史资源 ID |
| `revoke-identity EVENT_ID` | 撤销指定的身份关系事件 |

导入、删除和身份修正需要先停用 Echo 以释放写入锁。身份关系支持 `same-resource`、`resource-recording`、`recording-work`，目的实体通过 `recording:`、`work:` 加自选稳定标识指定。导入接受 Echo 格式目录，NDJSON 用于报告和数据检查。
