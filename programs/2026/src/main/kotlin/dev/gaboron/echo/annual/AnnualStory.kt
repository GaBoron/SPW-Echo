package dev.gaboron.echo.annual

import java.time.Instant
import java.util.Locale
import java.time.LocalDate
import java.time.temporal.ChronoUnit

private fun LocalDate.label() = "${monthValue} 月 ${dayOfMonth} 日"
private fun Long.duration() = when {
    this == 0L -> "0 分钟"
    this >= 3600000 -> "${this / 3600000} 小时 ${this / 60000 % 60} 分"
    this >= 60000 -> "${this / 60000} 分钟"
    this >= 1000 -> "${this / 1000} 秒"
    else -> "不足 1 秒"
}

private fun ListeningYear.artists(id: String): List<String> =
    (field(id, "performingArtists") ?: field(id, "artistsRaw")).orEmpty()
        .lines().map(String::trim).filter(String::isNotBlank).distinct()

private fun ListeningYear.title(id: String?) = field(id, "title") ?: "未命名曲目"

private fun ListeningYear.rankings() = buildList {
    if (tracks.isEmpty()) return@buildList
    val top = tracks.entries.sortedByDescending { it.value.ms }
    val (leader, time) = top.first()
    val share = (time.ms * 100.0 / days.values.sum()).toInt()
    val credit = artists(leader).joinToString("、")
    add(Sheet("Tracks", tracks.size.toString(), "首不同的歌",
        if (tracks.size == 1) "这一首，独占歌单" else "听得最久的几首歌",
        if (share >= 50) "第一首就占了全年收听的 $share%" else "按累计收听时长排列",
        top.take(5).map { "${it.value.ms.duration()}    ${title(it.key)}" },
        art = top.take(5).map { cover(it.key) }))
    add(Sheet("On repeat", time.days.size.toString(), "天听过这首歌", title(leader),
        listOf("累计 ${time.ms.duration()}", credit).filter(String::isNotBlank).joinToString("  ·  "), bars = time.months, art = listOf(cover(leader))))
    val (repeatId, replay) = top.maxBy { it.value.plays.size }
    if (replay.plays.size > 1) {
        add(Sheet("Replay", replay.plays.size.toString(), "次播放", title(repeatId),
            if (repeatId == leader) "听得最久，也是播放次数最多的一首"
            else "播放次数最多的一首，分布在 ${replay.days.size} 天里", bars = replay.months, art = listOf(cover(repeatId))))
    }
    val gap = top.asSequence().flatMap { (id, track) ->
        track.days.zipWithNext { a, b -> Triple(id, a, b) }
    }.maxByOrNull { ChronoUnit.DAYS.between(it.second, it.third) }
    if (gap != null) {
        val (id, a, b) = gap
        val distance = ChronoUnit.DAYS.between(a, b)
        if (distance >= 7) add(Sheet("Reunion", distance.toString(), "天后，又听见", title(id),
            "${a.label()}  →  ${b.label()}", bars = tracks.getValue(id).months, art = listOf(cover(id))))
    }
    val soundtrack = (0..3).mapNotNull { q ->
        val best = top.maxBy { it.value.quarter(q) }
        if (best.value.quarter(q) == 0L) null else q to best.key
    }
    if (soundtrack.size > 1) {
        val distinct = soundtrack.map { it.second }.distinct().size
        add(Sheet("Seasons", distinct.toString(), "首季度代表曲",
            if (distinct == 1) "每季榜首都是它" else "每一季，都有自己的旋律",
            "每季累计听得最久的一首",
            soundtrack.map { (q, id) -> "${q * 3 + 1}–${q * 3 + 3} 月    ${title(id)}" },
            art = soundtrack.map { cover(it.second) }))
    }
    if (tracks.size > 1 && days.size > 1) {
        val returning = top.count { it.value.days.size > 1 }
        val regular = top.maxBy { it.value.days.size }
        add(Sheet("Encore", returning.toString(), "首歌在不同日子响起",
            if (returning > 0) title(regular.key) else "每天都换一份歌单",
            if (returning > 0) "出现天数最多，陪你度过 ${regular.value.days.size} 天"
            else "每首歌都只在一天里出现过",
            bars = if (returning > 0) regular.value.months else months,
            art = if (returning > 0) listOf(cover(regular.key)) else emptyList()))
    }
    val performers = sortedMapOf<String, Long>()
    val albums = sortedMapOf<String, Long>()
    val recordings = mutableMapOf<String, String>()
    val covers = mutableMapOf<String, MutableList<String>>()
    for ((id, track) in top) {
        for (artist in artists(id)) {
            performers.merge(artist, track.ms, Long::plus)
            field(id, "title")?.let { recordings.putIfAbsent(artist, it) }
        }
        val album = field(id, "album") ?: continue
        val by = field(id, "albumArtistsRaw")
        val name = if (by == null) album else "$album · $by"
        albums.merge(name, track.ms, Long::plus)
        val candidates = covers.getOrPut(name) { mutableListOf() }
        if (candidates.size < 3 && id.startsWith("spw:")) candidates.add(id)
    }
    fun chart(section: String, totals: Map<String, Long>, unit: String, heading: String, note: String) {
        if (totals.isEmpty()) return
        val ranked = totals.entries.sortedByDescending { it.value }.take(5)
        add(Sheet(section, totals.size.toString(), unit, heading, note,
            ranked.map { "${it.value.duration()}    ${it.key}" },
            art = ranked.map { (name, _) ->
                if (section == "Artists") ArtRef(name, recordings[name].orEmpty())
                else ArtRef(resources = covers.getValue(name))
            }))
    }
    chart("Artists", performers, "个艺人署名", "最常听的声音", "合唱曲目为每位已标注的艺人计时")
    chart("Albums", albums, "张有记录的专辑", "停留最久的专辑", "按专辑名与专辑艺人归集")
}

internal fun ListeningYear.story() = buildList {
    val total = days.values.sum()
    val source = when {
        damaged -> "部分记录无法读取，仅统计可用片段"
        total == 0L -> "这一年还没有可用的收听记录"
        hostMs == total -> "来自 SPW，按播放开始时间统计"
        hostMs > 0 -> "含 SPW 记录 ${hostMs.duration()}，按开始时间统计"
        else -> "来自 Echo 的收听记录"
    }
    val divisor = when {
        total >= 3600000 -> 3600000L
        total >= 60000 -> 60000L
        else -> 1000L
    }
    val unit = when (divisor) {
        3600000L -> "小时"
        60000L -> "分钟"
        else -> "秒"
    }
    add(Sheet("Annual", if (total in 1..999) "<1" else (total / divisor).toString(), unit,
        if (total == 0L) "2026，留白" else "共听了 ${total.duration()}", source))
    if (total == 0L) return@buildList

    fun bookend(firstPage: Boolean) {
        val (at, id) = if (firstPage) first!! else last!!
        if (id == null) return
        val date = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        add(Sheet(if (firstPage) "Opening" else "Finale", "${date.monthValue}.${date.dayOfMonth}",
            if (firstPage) "最早的收听记录" else "最后的收听记录", title(id),
            artists(id).joinToString("、").ifBlank { date.label() }, bars = tracks.getValue(id).months, art = listOf(cover(id))))
    }
    bookend(true)
    val count = days.size
    var streak = 0
    var run = 0
    var previous: LocalDate? = null
    for (day in days.keys) {
        run = if (previous?.plusDays(1) == day) run + 1 else 1
        streak = maxOf(streak, run)
        previous = day
    }
    val calendar = LongArray(start.lengthOfYear())
    days.forEach { (day, ms) -> calendar[day.dayOfYear - 1] = ms }
    add(Sheet("Days", count.toString(), "天有音乐", when {
        count == 1 -> "这一天，音乐响起"
        count == calendar.size -> "一天也没有落下"
        streak == 1 -> "有音乐的日子，散落在这一年"
        else -> "最长连续听了 $streak 天"
    }, "${days.firstKey().label()} 至 ${days.lastKey().label()}，收听日均 ${(total / count).duration()}", bars = calendar))
    if (count > 1) {
        val peak = days.maxBy { it.value }
        val month = months.indices.maxBy { months[it] }
        add(Sheet("Months", (month + 1).toString(), "月听得最久", months[month].duration(),
            "从一月到十二月，有 ${months.count { it > 0 }} 个月有记录", bars = months))
        val seasons = LongArray(4) { months.slice(it * 3..it * 3 + 2).sum() }
        val q = seasons.indices.maxBy { seasons[it] }
        if (seasons.count { it > 0 } > 1) {
            add(Sheet("Quarters", (q + 1).toString(), "季度听得最久", "${3 * q + 1} 月至 ${3 * q + 3} 月",
                "这一季听了 ${seasons[q].duration()}", bars = seasons))
        }
        add(Sheet("Peak", "${peak.key.monthValue}.${peak.key.dayOfMonth}", "听得最久的一天",
            peak.value.duration(), "这一天的收听占全年 ${String.format(Locale.ROOT, "%.2f", peak.value * 100.0 / total)}%"))
        val w = weekdays.indices.maxBy { weekdays[it] }
        val weekend = weekdays[5] + weekdays[6]
        add(Sheet("Week", "0${w + 1}", "星期${"一二三四五六日"[w]}听得最久",
            when {
                weekend > total - weekend -> "超过一半的音乐在周末响起"
                weekend == total - weekend -> "周末和工作日各占一半"
                else -> "周一至周五听得更多"
            },
            "周末累计 ${weekend.duration()}", bars = weekdays))
    }
    val h = hours.indices.maxBy { hours[it] }
    add(Sheet("Hours", h.toString().padStart(2, '0'), "点到 ${h + 1} 点", when (h) {
        in 0..4 -> "夜深了，音乐还醒着"
        in 5..10 -> "从清晨的第一段旋律开始"
        in 11..13 -> "午间，给耳朵留一点时间"
        in 14..17 -> "午后的声音最饱满"
        else -> "入夜，听歌的时间到了"
    }, "全天 24 小时里，这一小时累计 ${hours[h].duration()}", bars = hours))
    addAll(rankings())
    if (first?.second != last?.second || count > 1) bookend(false)
    add(Sheet("2026", plays.size.toString(), "次播放记录", when {
        tracks.isEmpty() -> "这一年，记下了听歌时长"
        tracks.size == 1 -> "一首歌，也能写完一年"
        plays.size > tracks.size * 3L -> "熟悉的歌，值得一听再听"
        else -> "这一年，听见了不同的声音"
    }, "${total.duration()}  ·  $count 天  ·  ${tracks.size} 首可识别曲目"))
}
