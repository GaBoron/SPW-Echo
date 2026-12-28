# Echo 事件与字段

事件封装和读法见 [.echo 文件格式](echo-format.md)。`data` 中的数值和布尔值使用十进制字符串及 `true`、`false`。可选字段缺席通常表示该次未观测到。补采事件沿用格式 1，从 `capture.capabilities.data.supportRevision=3` 的会话开始出现。

## 来源与精度

| 来源 | 解释 |
| --- | --- |
| `spw.callback`、`spw.lyrics_callback` | 公开 Workshop 回调，时间是 Echo 接到回调的时刻。 |
| `spw.snapshot`、`spw.library` | 公开接口返回的当前状态或曲库快照。比较只约束两次成功观测之间的变化。 |
| `spw.internal`、`spw.internal.queue`、`spw.internal.library` | SPW 1.21.0 的内部方法、状态流或曲库记录。状态和队列约每 2 秒取样，命令是宿主的请求入口，含 `phase=requested` 时需要另找结果证据。 |
| `spw.file_header_tags` | 由宿主带的本地音频标签读取器返回。图像、音频数据和未列出的自由文本标签不进入事件。 |
| `spw.listen` | 从宿主收听历史只读取得的记录。时间为宿主记录的收听起点。 |
| `echo`、`echo.supplement`、`echo.maintenance`、`echo.identity_pending` | Echo 产生的区间、维护、覆盖状态与身份等待记录。由证据得到的区间保留原因和精度。 |

旧版、新版或不同权限下的记录可以混读。先检查采集覆盖和对应能力，再解释没有事件的周期。曲目用 `spw:` 资源标识引用，异常形态的宿主 ID 使用 `spw-digest:` 指纹，无宿主 ID 时可用 `local:` 路径指纹。歌单资源以 `playlist:` 引用，后接宿主歌单标识的 SHA‑256。它们用于本地关联。

## 播放、区间与歌词

| 事件 | 字段与语义 |
| --- | --- |
| `player.state`、`player.is_playing` | `value` 是宿主状态（如 `Ready`、`Buffering`、`Idle`、`Ended`）或正在播放信号。 |
| `player.media` | 信封 `resource` 是新曲目，`previousResource` 可标出旧曲目。身份尚待公开快照确认时资源可空。 |
| `player.seek` | `targetMs`，以及可用的 `previousObservedMs`、`previousObservedUtcMs`、`previousObservedAgeMs`。 |
| `player.position_discontinuity` | `kind`、`fromMs`、`toMs`、`fromUtcMs`、`fromMonotonicNs`、`elapsedMs`、可选的 `previousPlay`。同一曲目短时间从曲尾附近到曲首时，跳转或位置变化可带 `positionPattern=near_end_to_near_start` 与 `durationMs`。 |
| `play.open`、`play.close` | 使用 `play` 标识。开始记录的 `related` 可引用前一播放，`priorObservedPositionMs`、`priorObservedUtcMs` 记录最近位置。结束保留 `reason`（如换曲、停用采集、`state_Ended`）及可用的 `lastObservedMs`。 |
| `play.position_anchor` | `positionMs`、`reason`、`playerState`、`isPlayingSignal`。单个位置样本用于确认观察点。 |
| `play.interval`、`play.stationary` | `fromPositionMs`、`toPositionMs`、`fromMonotonicNs`、`elapsedMs`、`reason`、`precision`、`sampleDeltasMs`。分别表示位置支持的播放与连续位置停滞。 |
| `play.activity` | `elapsedMs`、`fromMonotonicNs`、`reason`、`precision=player_state_only`，记录播放器状态支持的活动窗口。 |
| `listen.host`、`listen.host_backfill` | `elapsedMs` 为宿主保存的总时长。`related` 是宿主记录标识指纹，可关联同一条宿主记录的更新。附带可用的曲目元数据，`performingArtists` 每行一位表演艺人。补录类型用于首次启用前和关闭期间的历史。宿主记录不含曲中位置、暂停轨迹或结束原因。 |
| `lyrics.media_observed`、`lyrics.native_fallback_requested` | 加载相关信号和可用的曲目资源。 |
| `lyrics.timeline` | `lines`、`wordTiming`、`translationPresent`。空时间轴可以来自尚未完成加载等多种情况。 |
| `player.command`、`player.source_context` | `operation`、`phase`，可有 `index`、`startPlaying`、`surface`。包括前后切换、播放、暂停、停止、选择队列行和上下文菜单开始播放请求。 |
| `player.audio_source`、`player.ownership` | `kind` 为 `Track`、`MusicVideo`、`Switching` 或 `Error`，可能有 `trackResource` 或 `status`。独立的 `role` 是宿主播放所有者分类。 |

`sampleDeltasMs` 是以分号分组的 `单调毫秒增量,曲中毫秒增量,墙钟校正毫秒`。从 `intervalStartUtcMs` 出发，加上每组的单调增量及墙钟校正可重建 UTC 样本。单调增量可用于累计实际经过时间，曲中增量用于重建播放覆盖。旧记录若只有首尾点，仍可按首尾使用。累积位置有证据的时长应使用 `play.interval`，解析 `play.activity` 和 `play.stationary` 时应考虑重叠。

重播、循环、跳过与自然收尾需要结合曲目、队列模式、宿主结束信号、命令请求和位置变化来判断。一次同曲回退可能来自重复播放、拖动或重新选中。报告可保留多条证据和不确定分类。

## 队列、设置和使用

| 事件 | 字段与语义 |
| --- | --- |
| `queue.state` | `mode`（`Circle`、`CircleEnd`、`RepeatOne`、`Random`）、`normalIndex`、`randomIndex`、`readyToSave`，以及可用的 `entryId`、`previousEntryId`。信封中的资源与关联资源分别指这次与上次观测的活动项。索引可能为 −1。 |
| `queue.command` | `operation`、`phase`，可有 `index`、`size`、`fromIndex`、`toIndex`。 |
| `queue.patch` | `related` 为此次修改批次。字段 `lane` 区分 `normal` 与 `random`，`reset` 为真时从空列表开始。以 `start` 为零基索引删除 `removed` 项，再插入 `inserted` 项，最终长度为 `size`。 |
| `queue.entries`、`queue.complete` | 同一个 `related` 批次。分块从 `offset` 写入插入项。每行用 Tab 分隔宿主队列项编号和可空的曲目资源。只有收到 `queue.complete` 且行数完整时才应用补丁。 |
| `settings.state` | `volume` 为 SPW 保存的音量标量，`speed` 为宿主返回的倍率。还可有 `replayGainEnabled`、`autoMixEnabled`、`powerSaving`、`engineMode`、`exclusiveConfigured`、`mainWindowVisible`、`desktopLyrics`、`playerLyrics`、`playerLyricsSubText`、`desktopLyricsSubText`、`romanizationMode`、`lyricsRetrievalOrder`。 |
| `settings.command`、`output.command` | `operation`、`phase`、可选的 `value`（宿主音量、速度或增益参数）或 `enabled`。输出设备选择仅记录收到选择请求。 |
| `output.state` | `devices`、`selection`（跟随系统或指定设备）、`selectedDeviceEnabled`、`selectedDeviceFlags`（宿主位标志）、`streamInfo`、`outputSampleRateHz`、`outputChannels`、`outputBitDepthMode`。描述输出端的状态。 |
| `usage.route` | `page` 是许可列表中的页面类别，`navigation` 是跳转、替换、前进或返回。 |
| `usage.search` | `category`、`signal`。曲库查询入口可发出 `query_dispatched`。搜索面板发出 `panel_opened` 或 `panel_closed`，类别来自当时已知的页面。 |
| `usage.lyrics`、`usage.window`、`usage.player_sheet` | `operation`、`phase`、可选的 `visible`。分别记录歌词面板、主窗显示和播放器面板的请求。 |

队列项编号的作用域是当前宿主队列。随机顺序与普通顺序分别重建；每周或补采间断后的首个队列补丁会重新给出基线。音量为零只表明观测到的音量值。当前缺少系统静音或物理扬声器类型的可信来源。

## 曲目、曲库与歌单

| 事件 | 字段与语义 |
| --- | --- |
| `track.snapshot` | `title`、`artistsRaw`、`album`、`albumArtistsRaw`、`genreRaw`、`year`、`discTrackNumber`（宿主合成编号）、`durationMs`、`favorite`、`previousFavorite`、`readable`、`locationFingerprint`。档案按实际提供的字段写入。 |
| `track.snapshot` 中的内部音频字段 | `audioFieldsSource`、`librarySampleRateHz`、`libraryBitrateRaw`、`libraryBitsPerSample`、`fileSizeBytes`、`libraryAddedTime`、`libraryModifiedTime`、`replayGainTrackDb`、`replayGainAlbumDb`、`replayGainTrackPeak`、`replayGainAlbumPeak`、`replayGainDefaultTuple`、`hostAudioHash`。默认标志表示两个增益均为 0 且两个峰值均为 1，宿主没有另外提供原始标签是否存在。音频哈希由宿主提供，应当作不透明的关联值。 |
| `track.audio_file` | `status`、`tagStatus`、`containerLabel`、`encodingLabel`、`sampleRateHz`、`bitrateHeader`、`bitsPerSample`、`channelsLabel`，以及已有的 `bpmTag`、`musicalKeyTag`、`languageTag`、`releaseDateTag`、`originalReleaseDateTag`、`isrc`、MusicBrainz 的录音、发行曲目、发行、艺人、专辑艺人与作品 ID。码率保留标签读取器的原值。 |
| `track.embedded_artwork` | `embeddedSha256` 或 `status=not_returned`。 |
| `library.begin`、`library.complete` | `related` 为同次比较的批次标识。开始含 `mode`、`size`，完成可带 `previousSnapshot`。 |
| `library.present`、`library.observed_added`、`library.observed_removed` | 曲库基线成员、比较中观察到的加入或移除，分别保留资源和比较批次。 |
| `library.track_changed`、`library.favorite_changed` | `fields` 是变化字段名列表。收藏变化提供 `previous` 和 `value`，对应信封保留资源及比较批次。 |
| `library.command`、`playlist.command` | `operation`、`phase`、可选的 `count`。描述入库或更新、执行删除、歌单内容或元数据修改请求。 |
| `playlist.snapshot`、`playlist.observed_removed` | 歌单概要提供 `observation`（基线、加入或变化）、`hostCreatedTime`、`sort`、`descending`、`membership`。可能附带 `titleChanged`、`descriptionChanged` 和成员数 `size`。移除来自两次快照的比较。 |
| `playlist.entries`、`playlist.complete` | 成员使用和 `playlist.snapshot` 相同的 `related` 批次。块的 `offset` 为零基序号，`rows` 每行一个曲目资源，空行形容未解析的成员，保留空行和重复项。仅在批次完整时替换成员顺序。 |
| `identity.link`、`identity.revoke` | 人工关系声明 `kind`、`subject`、`target`。撤销事件通过 `related` 引用被撤销的关系。 |

文件标签是作者或标签工具写入的值，BPM、调性和语言的可信度依赖原标签。ReplayGain 是已有的增益与峰值信息，与 LUFS 实测响度采用不同口径。插件不为这些事件额外解码音频。可选的[独立分析程序](audio-analysis.md)通过资源与位置指纹关联实测值，结果保存在周文件之外。

## 会话、时钟与覆盖

| 事件 | 字段与语义 |
| --- | --- |
| `session.open`、`session.close` | Echo 的运行边界。开始可带 `spwVersion`、`echoVersion`、`channel`、`os`、`api`。 |
| `capture.enabled`、`capture.paused`、`capture.heartbeat` | 采集范围及可用性心跳。 |
| `capture.capabilities`、`capture.capability`、`capture.unavailable` | 采集版本与域，或具体的 `capability`、`status`、`detail`、`reason`。权限、方法绑定和读取故障可独立发生。 |
| `coverage.gap`、`coverage.supplement_gap` | 主播放通道或补采通道存在缺口，可带 `reason`、`dropped`、`elapsedMs`。补采缺口只影响补采解释。 |
| `capture.interrupted` | 通过 `related` 指向上次未正常收尾的会话，带 `lastDurableUtc`、`lastEvent`、`precision`。 |
| `clock.discontinuity`、`clock.zone` | `previousUtc`、`wallDeltaMs`、`monotonicDeltaMs`，或 `previousZone`、`previousOffset`。 |
| `storage.initialized`、`storage.commit_anchor`、`storage.damage`、`storage.import` | 分别保存 `format`、`previousForceUtc`、`file`/ `offset`/ `reason`、`records`/ `duplicates`。导入事件保持原会话和事件 ID，新导入批次写入 `importBatch`，之前的可保存在 `previousImportBatch`。 |
