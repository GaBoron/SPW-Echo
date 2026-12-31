package dev.gaboron.echo.annual

import dev.gaboron.echo.previewapi.*
import dev.gaboron.echo.reportapi.*

class AnnualPreview : ReportPreview {
    override fun titles() = listOf("全年时长", "开篇曲", "收听日历", "月份", "季度", "峰值日", "星期",
        "时钟", "单曲榜", "年度单曲", "重播", "重逢", "季度代表曲", "跨日重听", "艺人", "专辑", "年末曲", "尾声")

    override fun typical(period: ReportInput) = sample(period, 20).copy(artwork = SampleArt)

    override fun variants(period: ReportInput, typical: PreviewData, result: ByteArray): List<PageVariant> {
        val program = AnnualReport()
        val main = program.decode(result)
        // A small history skips chapters. Match by chapter so Studio still compares like pages.
        fun variant(label: String, data: PreviewData, vararg sections: String): PageVariant {
            val input = object : ReportInput by period {
                override fun readEvents(events: java.util.function.Consumer<ReportEvent>,
                                        damage: java.util.function.Consumer<ReportDamage>) {
                    data.events.forEach(events::accept)
                }
                override fun readStatisticsEvents(events: java.util.function.Consumer<ReportEvent>,
                                                  damage: java.util.function.Consumer<ReportDamage>) {
                    super<ReportInput>.readStatisticsEvents(events, damage)
                }
            }
            val alternative = program.decode(program.calculate(input)).associateBy { it.section }
            val pages = main.indices.filter { main[it].section in sections && main[it].section in alternative }
            val aligned = main.map { alternative[it.section] ?: it }
            return PageVariant(label, pages.map { it + 1 }.toSet(), PreviewData(result = program.encode(aligned), artwork = SampleArt))
        }
        return listOf(
            PageVariant("没有本地图片", main.indices.filter { main[it].art.isNotEmpty() }.map { it + 1 }.toSet(),
                PreviewData(result = result)),
            variant("不同的季度代表曲", sample(period, 17), "Seasons"),
            variant("双休日与工作日各半", pair(period, false), "Week", "Encore", "2026", "Annual", "Opening"),
            variant("混合记录", pair(period, true), "Annual"),
            variant("没有记录", PreviewData(), "Annual"),
            variant("只有一首", sample(period, 2, single = true), "Annual", "Days", "Tracks", "On repeat", "2026"),
            variant("全年满勤 · 午后", sample(period, 15, daily = true), "Days", "Hours", "Tracks",
                "On repeat", "Replay", "Seasons", "Encore", "Artists", "Albums"),
            variant("周末 · 晨间", sample(period, 7), "Days", "Week", "Hours"),
            variant("午间", sample(period, 12), "Hours"),
            variant("凌晨", sample(period, 1), "Hours"),
            variant("仅有时长", sample(period, 9, single = true, anonymous = true), "2026")
        )
    }

    private fun pair(period: ReportInput, mixed: Boolean): PreviewData {
        val events = listOf(1L, 2L).map { day ->
            val time = period.start().plusDays(day).atStartOfDay(period.calendarZone()).toInstant().toEpochMilli()
            val host = mixed && day == 2L
            ReportEvent(if (host) time else time + 25000, 0, period.calendarZone().id, 0, "short-$day", 1,
                if (host) "listen.host" else "play.interval", "preview", "p$day", "t$day", "k$day",
                mapOf("elapsedMs" to "25000"), if (host) null else time, null)
        }
        return PreviewData(events = events)
    }

    private fun sample(period: ReportInput, hour: Int, single: Boolean = false,
                       daily: Boolean = false, anonymous: Boolean = false): PreviewData {
        val events = mutableListOf<ReportEvent>()
        val songs = listOf("日落之前", "南风", "岛屿来信", "深夜列车", "晨间散步", "山居", "潮汐")
        val artists = listOf("小满", "海岸线乐团", "白露", "远山", "北岛", "晴空", "灯塔")
        for (day in 0..364) {
            val date = period.start().plusDays(day.toLong())
            if (single && day > 0) break
            if (!daily && !single && (if (hour == 7) date.dayOfWeek.value != 7 else day % 5 == 1)) continue
            val count = if (single) 1 else 3 + day % 9
            repeat(count) { i ->
                val song = when {
                    single -> 0
                    hour == 17 -> (date.monthValue - 1) / 3
                    i == 0 && (day == 0 || day >= 357 && hour == 7 || day == 364) -> 6
                    daily && i < 7 -> 0
                    else -> (day + i * 3) % 6
                }
                val name = if (daily && song == 0) "一直走到那条长街的尽头再回过头来看我们的夏天" else songs[song]
                val slot = if (!single && i < 3) (day + i) % 24 else hour
                val time = date.atTime(slot, i * 5).atZone(period.calendarZone()).toInstant().toEpochMilli()
                val key = "sample-${events.size}"
                val duration = if (daily && song != 0) 120000L else (90 + song * 29) * 1000L
                events += ReportEvent(time, 0, period.calendarZone().id, 0, key, 1L,
                    "listen.host_backfill", "preview", null, if (anonymous) null else "spw:sample-$song", key,
                    mapOf("elapsedMs" to duration.toString(), "title" to name, "performingArtists" to artists[song],
                        "album" to "第 ${song + 1} 号公路"), null, null)
            }
        }
        return PreviewData(events = events)
    }
}
