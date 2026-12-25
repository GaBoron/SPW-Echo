<p align="center">
  <img src="src/main/resources/dev/gaboron/echo/sidebar/echo-sidebar.svg" alt="Echo" width="112" height="112">
</p>

<h1 align="center">Echo for SPW</h1>

<p align="center">让每一段聆听，都成为值得收藏的回忆。</p>

<<<<<<< Updated upstream
<p align="center"><a href="https://steamcommunity.com/sharedfiles/filedetails/?id=3851222628"><img src="docs/badges/workshop.svg" alt="创意工坊"></a> <a href="https://github.com/GaBoron/SPW-Echo/releases/latest"><img src="docs/badges/release.svg" alt="最新版本"></a> <img src="docs/badges/windows.svg" alt="Windows"> <img src="docs/badges/spw-120.svg" alt="SPW 1.20.0"> <a href="#安装与使用"><img src="docs/badges/install.svg" alt="安装指南"></a> <a href="PRIVACY.md"><img src="docs/badges/privacy.svg" alt="隐私政策"></a> <a href="LICENSE"><img src="docs/badges/mit.svg" alt="MIT 许可证"></a></p>
=======
<p align="center">
  <a href="https://steamcommunity.com/sharedfiles/filedetails/?id=3851222628"><img src="https://img.shields.io/badge/Steam-Workshop-171a21?logo=steam&amp;logoColor=white" alt="Steam Workshop"></a>
  <a href="https://github.com/GaBoron/SPW-Echo/releases/latest"><img src="https://img.shields.io/github/v/release/GaBoron/SPW-Echo?color=8B5CF6" alt="Latest release"></a>
  <img src="https://img.shields.io/badge/Platform-Windows-0078D4?logo=windows&amp;logoColor=white" alt="Windows">
  <img src="https://img.shields.io/badge/SPW-1.21.0-E69236" alt="SPW 1.21.0">
  <a href="PRIVACY.md"><img src="https://img.shields.io/badge/Privacy-Local%20First-168a73?logo=shield&amp;logoColor=white" alt="Local First"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-D5A021" alt="MIT License"></a>
</p>
>>>>>>> Stashed changes

Echo 是为 Salt Player for Windows（SPW）打造的本地听歌记录与音乐卡片收藏插件。每个月、每一年，将你的聆听足迹凝结成一张专属收藏卡片。

## 特色

- **限定收藏卡片**：每期拥有独立的视觉主题、封面及报告内容。
- **静态与动态封面**：达到不同收听时长门槛，即可获得对应档位的收藏资格。
- **个性化听歌报告**：回顾收听时长、音乐偏好与聆听习惯。
- **沉浸式阅读**：体验正文入场动画与立体翻页效果。
- **本地记录**：听歌历史与个人报告均在本机处理和保存，无需注册账号。

## 收藏条件

| 报告类型 | 静态封面 | 动态封面 |
| --- | ---: | ---: |
| 月度报告 | 1 小时 | 15 小时 |
| 年度报告 | 12 小时 | 180 小时 |

达到收听门槛后，报告将在对应周期结束并正式发行后生成。静态与动态封面共用报告正文，未达到最低门槛的期号在结算后隐藏。已收藏的报告及下载完成的资源可在本机离线查看。

## 安装与使用

1. 确认使用兼容的 SPW 1.21.0 版本，在 [Steam 创意工坊](https://steamcommunity.com/sharedfiles/filedetails/?id=3851222628) 订阅 Echo 并启用。
2. 授予音乐库读取与类转换权限，以使用完整的采集功能和侧栏入口。
3. 从 SPW 主侧栏的「Echo」进入收藏页，首次打开时阅读并确认隐私条款。

Echo 在启用且采集未暂停时记录播放历史。侧栏出现 `NEW` 时，打开 Echo 即可确认新报告；收藏页右下角显示当前采集状态。

## 隐私与数据

Echo 不上传听歌历史或个人报告，不需要账号。报告资源通过网络下载，艺人画像可按配置从公开服务获取，也可关闭联网画像查询。详细数据处理方式见 [隐私条款](PRIVACY.md)。

## 开发与构建

使用 JDK 25，在 Git Bash 中运行 `./gradlew plugin cliJar`。在 SPW 创意工坊本地导入 `build/libs/spw-echo-x.y.z.spmod` 并启用。示例文件名中的 `x.y.z` 请替换为实际版本号。

报告设计与发行资源独立维护在 [reports 分支](https://github.com/GaBoron/SPW-Echo/tree/reports)，使用 Echo Studio 预览和验证，无需重新构建正式插件。

[采集与兼容性](docs/backend.md) · [.echo 文件格式](docs/echo-format.md) · [事件定义](docs/echo-events.md) · [收藏报告发行](docs/report-editions.md) · [隐私说明](PRIVACY.md)

## 查询与维护

Windows 默认数据目录是 `%LOCALAPPDATA%\SPW Echo`，周记录保存在其中的 `history` 文件夹。命令行也支持通过 `--data DIRECTORY` 指定其他数据目录，例如用于检查备份。以北京时间 2026 年 12 月为例，起止时间换算成 UTC 后可导出原始事件。

```bash
java -jar build/libs/spw-echo-cli-x.y.z.jar export 2026-11-30T16:00:00Z 2026-12-31T16:00:00Z december.ndjson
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
