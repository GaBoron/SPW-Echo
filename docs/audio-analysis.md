# 独立离线音频分析

这是源码仓库里的可选 Python 程序，默认关闭。SPW 和插件不启动它，也不等待它。它读取已落盘的历史和指定目录中的本地文件，为月报和年报离线准备数据。现有卡片、收藏条件、事件格式和采集开关保持原样。

## 使用

在源码根目录使用 Python 3.12。以下为 PowerShell 示例。安装依赖可能联网，分析与导出均可断网运行。仅指定自己有权分析的本地音乐目录，避免网络挂载、云占位文件或其他程序可随意改写的目录。数据目录与音乐目录必须分开。

```powershell
py -3.12 -m venv .venv
$py = ".\.venv\Scripts\python.exe"
& $py -m pip install -r tools/audio/requirements.txt
$data = "$env:LOCALAPPDATA\SPW Echo"
$music = "D:\Music"
$tool = "tools/analyze_echo.py"
Start-Process $py -ArgumentList "$tool run --data `"$data`" --music `"$music`"" -WindowStyle Hidden
& $py $tool pause --data $data
& $py $tool resume --data $data
& $py $tool cancel --data $data
```

- 可先用 `& $py $tool once --data $data --music $music` 在前台跑一轮。若已暂停，先执行 resume。run 每轮结束后至少休息 15 分钟，且休息时间不短于本轮耗时。
- 每个数据目录只允许一个工作进程。pause 在检查点暂停并保留暂停偏好，resume 解除暂停，cancel 终止任务并退出。再次显式执行 run 或 once 即重新授权启动。无登录自启。进程被杀后重新运行会从历史重建任务，复用已提交结果，中断的单个文件从头处理。采集暂停与分析暂停独立。
- 单进程串行，降低进程优先级，数值库限制为单线程，按 CPU 时间让出执行时间，目标约半个核心。累计每读 1 MiB 校验数据让出约 31 ms（约 32 MiB/s 持续读盘上限）。每秒音频、每个哈希块、抽样块和历史事件间检查控制状态。启动、系统 I/O 和单次解码调用可能延迟响应。
- 每轮按文件名顺序读 `history/YYYY-MM-DD.echo`，复用 v1 字典和校验。收听和位置索引各保留最近处理的 10,000 个不同资源。要求 play.interval、play.activity、listen.host 或 listen.host_backfill 的 elapsedMs 为正。通过 local: 后缀或 track.snapshot 的 locationFingerprint 匹配绝对路径 UTF-8 SHA-256，兼顾正反斜杠。路径大小写不同、缺失快照、已移动或超出索引范围可能漏掉。不会按标题猜测。跳过子目录链接、目录联接和文件符号链接。Windows 限固定或可移动盘，其他平台由使用者确保挂载点为本地。
- 支持 libsndfile 可解码的 WAV、FLAC、MP3、OGG、AIFF，单声道或双声道，8–192 kHz。每文件最多 2 GiB、2 小时。缓存核验采用两级校验：已索引且文件元数据（`fstat` 的设备、节点、大小、`mtime_ns`、`ctime_ns`）未变的文件，每轮扫描与导出仅读取首、中、尾各 16 KiB（合计最多 48 KiB，≤ 48 KiB 整文件读取）核对抽样指纹，命中则直接复用缓存，不再重算全量 SHA-256；一旦元数据或抽样指纹变化，回退到全量 SHA-256（内容未变则直接复用缓存且不重解码，内容已变则在扫描时重算、在导出时省略）。首次分析前后核对全量内容与文件状态。SQLite 按文件事务提交，结果缓存与路径索引各最多 10,000 条，按插入顺序淘汰。若外部工具在不改变大小与文件元数据的前提下仅局部改写首/中/尾 16 KiB 采样窗之外的字节，快速核验无法感知。

## 月报和年报

在结算前完成一次 once 或 run 扫描。每轮完成后，工具将本轮指定目录的结果原子替换到数据目录的 analysis.ndjson，空结果也会更新。中途取消保留上轮快照。报告只读取快照，不扫描音乐目录。报告程序通过 ReportInput.audio() 读取与 ListeningReport.audio() 相同的汇总。结算时保存汇总，延迟下载、重启和重新分析不会改变已结算的数据。旧档案和没有快照的报告保留原收听时长，实测覆盖为零。

- 只用 echo-pcm-v1 中状态为 ok 且有内容指纹的结果。按资源和位置指纹匹配，local: 自带位置，其他资源需要本期所读周文件中截至期末的唯一已知位置。位置冲突、内容冲突、静音、分析失败和无法匹配的时长仍计入总时长。不使用标签或 ReplayGain 补值。同一路径被替换时，快照只能描述上次扫描的文件。
- 权重为报告统计流中去重、按本地日历切分后的有效收听毫秒数。重复收听累加，宿主总量沿用原有匹配与起始时间归属规则。单独的播放器活动、播放开始和定位信号不加权。年报直接汇总全年收听记录。
- listeningMs 为全部收听时长，measuredMs 为至少有一项有效指标的时长。每项数值的 mean 为该项有效时长加权算术均值，coveredMs 为该项分母，缺失时分别为 null 和 0。musicalKeyMs 按调性累计时长，musicalKeyCoveredMs() 为其合计。各覆盖率用对应时长除以 listeningMs，总时长为零时无定义。
- BPM、综合响度、采样峰值、峰均比和起音密度均概括听过的曲目。LUFS 和 dB 值在原单位上取均值，不能据此推算连续播放音频的综合响度、实际耳边音量或最大峰值。动态指标采用峰均比 crestFactorDb，未测量响度范围 LRA。

## 单独导出

```powershell
& $py $tool export --data $data --music $music
```

在后台预先导出，避免在报告渲染线程扫描。标准输出为 NDJSON，每行含 resource、locationFingerprint 和 measured。以资源和位置关联历史，按 measured.sha256 区分内容，按 source 区分算法。导出只呈现当前仍有历史依据、位置匹配的文件。缺少缓存或已变化待处理时省略该行。文件超过大小限制时直接输出 too_large。结果描述当前文件，不能据此认定同一路径过去播放的一定是该版本。历史中的 bpmTag、musicalKeyTag 和 ReplayGain 等原样保留。

measured.source 为 echo-pcm-v1。status 可为 ok、silence（全零 PCM）、decode_error、unsupported、too_long、too_large。失败时没有测量值。null 表示不可判断，汇总时排除缺失项，并单列覆盖率。下表精度是输出分辨率。相关分数用于筛选，未经概率校准。

| 字段 | 单位和口径 |
| --- | --- |
| sampleRateHz、channels、durationSeconds | Hz、通道数、解码时长（0.001 秒） |
| integratedLUFS | 0.01 LUFS。DeMan K 加权，各声道能量求和，400 ms 窗、约 100 ms 步长，−70 LUFS 绝对门限与均值下 10 LU 相对门限。不足一窗或未过门限留空 |
| samplePeakDbFS、crestFactorDb | 全曲采样峰值（0.01 dBFS，未做真峰值过采样）、峰值与全通道 RMS 比（0.01 dB） |
| bpm、periodicity、onsetsPerSecond | 前 120 秒内完整秒的约 10 ms RMS 上升沿，起音密度（0.001 次/秒）。至少 6 秒、6 个起音才估计约 60–200 BPM，输出到 0.1 BPM。归一化自相关峰约 0.35 以上，分数到 0.001。可能出现倍速、半速和切分误判 |
| musicalKey、keyCorrelation | 前 120 秒完整秒，至少 4 秒。逐秒 Hann 窗，65–1500 Hz 频谱功率折叠到十二音级。与大小调 Krumhansl–Kessler 模板相关分数到 0.001，至少三个显著音级、分数 ≥ 0.65、领先 ≥ 0.05。转调、泛音和非十二平均律可能误判 |

## 复现与限制

```bash
python -B tools/test_analysis.py -v
python -B tools/benchmark_analysis.py
```

Linux x86-64，Xeon Platinum 8573C，2 CPU 配额，Python 3.12.14、NumPy 2.3.5、SciPy 1.17.0、SoundFile 0.14.0、pyloudnorm 0.2.0。仅使用程序生成的素材。10 秒、48 kHz 单声道、峰幅 0.1 的 1 kHz 正弦理论约 −23 LUFS、−20 dBFS。另用同长度脉冲序列测试节拍。

| 编码 | LUFS | dBFS | 目标 → 实测 BPM | 周期分数 |
| --- | ---: | ---: | ---: | ---: |
| WAV | −23.00 | −20.00 | 120 → 120.0 | 0.939 |
| FLAC | −23.00 | −20.00 | 90 → 89.6 | 0.874 |
| MP3 | −23.13 | −19.51 | 120 → 120.0 | 0.939 |
| OGG Vorbis | −22.93 | −19.60 | 150 → 150.0 | 0.950 |

合成 C 大三和弦、A 小三和弦分别得到 C major、A minor，相关分数 0.834、0.889。测试还覆盖静音、短片段、反相双声道、门限、损坏输入、重复任务、文件替换、`mtime` 变动复用缓存、元数据不变时的抽样失效、历史删除和进程控制。30 分钟双声道 48 kHz FLAC 测得 −19.99 LUFS、−20.00 dBFS、峰均比 3.01 dB。单次测量耗时 8.11 秒、CPU 8.09 秒，整个基准进程峰值 RSS 93,844 KiB。计时不含生成素材、扫描、哈希或后台节流。

缓存命中核验开销对比（Windows 本机，Python 3.13，含 32 MiB/s I/O 限速）：

| 样本分布（约 2.93 GiB 实测 / 推算 30 GiB） | 方案 | 单轮读盘 | 耗时（Wall） | CPU 时间 |
| --- | --- | ---: | ---: | ---: |
| 100 × 30 MiB（无损推算 1,024 曲） | 旧全量 SHA-256 | 3,000 MiB / 30,720 MiB | ≥ 93.8 s / ≥ 16.0 min | 2.47 s / ~25.3 s |
| 100 × 30 MiB（无损推算 1,024 曲） | 元数据 + 48 KiB 抽样 | 4.69 MiB / 48.0 MiB（0.16%） | 0.18 s / ~1.8 s | 0.03 s / ~0.32 s |
| 300 × 10 MiB（有损推算 3,072 曲） | 旧全量 SHA-256 | 3,000 MiB / 30,720 MiB | ≥ 93.8 s / ≥ 16.0 min | 3.14 s / ~32.2 s |
| 300 × 10 MiB（有损推算 3,072 曲） | 元数据 + 48 KiB 抽样 | 14.06 MiB / 144.0 MiB（0.47%） | 0.92 s / ~9.4 s | 0.44 s / ~4.5 s |

未验证 Windows 实机与 SPW 并行播放、AIFF、真实曲库准确率或标准符合性。解码器能读出的部分损坏文件可能被当作正常音频。基准不能代表完整后台服务的耗时。
