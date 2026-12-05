package dev.gaboron.echo

import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken
import dev.gaboron.echo.ReportEdition
import dev.gaboron.echo.localHistory
import dev.gaboron.echo.previewapi.PreviewScenario
import dev.gaboron.echo.reportapi.ReportDamage
import dev.gaboron.echo.reportapi.ReportEvent
import dev.gaboron.echo.reportapi.ReportInput
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Base64
import java.util.function.Consumer
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.random.Random

internal val json = GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create()
internal val eventsType = object : TypeToken<List<ReportEvent>>() {}.type
internal val studioZone: ZoneId = ZoneId.systemDefault()
private val safeName = Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")
internal val periodPattern = Regex("[0-9]{4}(-(0[1-9]|1[0-2]))?")

internal fun localName(name: String): String = name.also {
    require(safeName.matches(it)) { "名称只能包含字母、数字、下划线和连字符：$it" }
}

internal fun writeJson(path: Path, value: Any) {
    Files.createDirectories(path.toAbsolutePath().parent)
    val pending = Files.createTempFile(path.toAbsolutePath().parent, ".studio-", ".json")
    pending.writeText(json.toJson(value) + "\n")
    Files.move(pending, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

internal data class StudioScenario(
    val label: String = "",
    val sample: String = "typical",
    val seed: Long = 1,
    val history: String? = null,
    val mapFrom: String? = null,
    val zone: String? = null,
    val events: List<ReportEvent>? = null,
    val result: String? = null,
    val pictures: Map<String, String> = emptyMap(),
    val pictureDirectory: String? = null,
    val pictureMode: String = "local"
) {
    fun resultBytes(): ByteArray? = result?.let { Base64.getDecoder().decode(it) }
    fun withResult(bytes: ByteArray?) = copy(result = bytes?.let { Base64.getEncoder().encodeToString(it) })

    fun input(edition: ReportEdition): ReportInput {
        val chosenZone = zone?.let(ZoneId::of)
        val source = when {
            events != null -> eventInput(edition, chosenZone ?: studioZone, events)
            history != null -> localHistory(edition, Path.of(history).toAbsolutePath(), chosenZone)
            else -> eventInput(edition, chosenZone ?: studioZone, simulated(edition, chosenZone ?: studioZone, sample, seed))
        }
        val anchor = mapFrom?.let(LocalDate::parse) ?: return source
        require(history != null || events != null) { "时间映射需要本地记录或原始事件。" }
        val days = ChronoUnit.DAYS.between(anchor, edition.start())
        if (days == 0L) return source
        val localZone = source.calendarZone()
        return object : ReportInput by source {
            override fun readEvents(events: Consumer<ReportEvent>, damage: Consumer<ReportDamage>) {
                source.readEvents({ event ->
                    val mapped = Instant.ofEpochMilli(event.utcMillis()).atZone(localZone).plusDays(days)
                    val millis = mapped.toInstant().toEpochMilli()
                    events.accept(ReportEvent(millis, event.monotonicNanos(), localZone.id, mapped.offset.totalSeconds,
                        event.session(), event.sequence(), event.type(), event.source(), event.play(), event.resource(),
                        event.related(), event.data(), event.intervalStart()?.plus(millis - event.utcMillis()), event.importBatch()))
                }, damage)
            }
        }
    }

    fun validate(): StudioScenario = apply {
        require(sample in samples) { "未知模拟场景：$sample" }
        require(pictureMode in listOf("local", "all", "partial", "none")) { "未知图片模式：$pictureMode" }
        require(mapFrom == null || history != null || events != null) { "时间映射需要本地记录或原始事件。" }
        mapFrom?.let(LocalDate::parse)
        zone?.let(ZoneId::of)
        resultBytes()
    }
}

internal fun eventInput(edition: ReportEdition, zone: ZoneId, values: List<ReportEvent>) = object : ReportInput {
    override fun id() = edition.id()
    override fun start() = edition.start()
    override fun end() = edition.end()
    override fun calendarZone() = zone
    override fun readEvents(events: Consumer<ReportEvent>, damage: Consumer<ReportDamage>) = values.forEach(events::accept)
}

internal fun ReportInput.readAll(reportDamage: (ReportDamage) -> Unit = {}): List<ReportEvent> =
    buildList { readEvents({ add(it) }, reportDamage) }

internal data class SceneChoice(
    val id: String,
    val label: String,
    val scenario: StudioScenario,
    val definition: PreviewScenario? = null,
    val saved: Boolean = false
)

internal class ScenarioStore(private val home: Path) {
    private fun file(id: String) = home.resolve("scenarios/${localName(id)}.json")
    fun save(id: String, scene: StudioScenario) = writeJson(file(id), scene.validate())
    fun read(id: String): StudioScenario = readFile(file(id))
    fun readFile(path: Path): StudioScenario = requireNotNull(json.fromJson(path.readText(), StudioScenario::class.java)) {
        "场景文件为空：$path"
    }.validate()
    fun saved(): List<SceneChoice> {
        val folder = home.resolve("scenarios")
        if (!folder.exists()) return emptyList()
        return Files.list(folder).use { files ->
            files.filter { it.fileName.toString().matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}[.]json")) }
                .sorted().map {
                    val id = it.fileName.toString().removeSuffix(".json")
                    val scene = readFile(it)
                    SceneChoice(id, scene.label.ifBlank { id }, scene, saved = true)
                }.toList()
        }
    }
}

internal val samples = linkedMapOf(
    "typical" to "典型收听", "empty" to "空记录", "sparse" to "单次播放",
    "heavy" to "高收听量", "single" to "单曲与单艺人", "long" to "长标题与多语言",
    "collaboration" to "合作艺人", "missing" to "缺少元数据和图片", "ties" to "并列排名",
    "night" to "跨午夜收听", "random" to "固定种子随机记录"
)

internal fun simulated(edition: ReportEdition, zone: ZoneId, sample: String, seed: Long): List<ReportEvent> {
    require(sample in samples) { "未知模拟场景：$sample" }
    val rng = Random(seed)
    val first = edition.start()
    val span = ChronoUnit.DAYS.between(first, edition.end()).toInt()
    val origin = first.atStartOfDay(zone).toInstant()
    val days = when (sample) {
        "empty" -> emptyList()
        "sparse" -> listOf(0)
        "ties" -> listOf(0, 1, 2, 3, 4)
        "single", "missing", "long", "night", "collaboration" -> listOf(0, 4, 10)
        "random" -> (0 until span).filter { rng.nextBoolean() }
        else -> (0 until span).filter { sample == "heavy" || it % 3 != 2 }
    }
    val names = listOf("候车室", "长路", "雨中来信", "旧日风声", "漫游", "沿海公路", "静默")
    val artists = listOf("陈舟", "远岸", "林见", "青木", "晚沙", "远岸", "青木")
    return buildList {
        for (day in days) {
            val plays = when (sample) {
                "sparse", "ties" -> 1
                "heavy" -> 40
                "random" -> rng.nextInt(1, 18)
                else -> 6 + day % 8
            }
            repeat(plays) { slot ->
                val track = if (sample in listOf("single", "sparse")) 0 else (day + slot) % names.size
                val play = "studio-$day-$slot"
                val resource = "spw:studio-$track"
                val start = first.plusDays(day.toLong()).atTime(
                    if (sample == "night") 23 else 6 + (slot + day) % 17,
                    if (sample == "night") 57 else slot % 6 * 8).atZone(zone).toInstant()
                val duration = when (sample) {
                    "heavy" -> 540_000L
                    "ties" -> 120_000L
                    "random" -> rng.nextLong(60_000, 420_001)
                    else -> 120_000L + track * 30_000
                }
                val end = start.plusMillis(duration)
                fun addEvent(type: String, time: Instant, fields: Map<String, String> = emptyMap(), from: Long? = null) {
                    val whenLocal = time.atZone(zone)
                    add(ReportEvent(time.toEpochMilli(), (time.toEpochMilli() - origin.toEpochMilli()) * 1_000_000,
                        zone.id, whenLocal.offset.totalSeconds, "studio", size.toLong() + 1,
                        type, "echo", play, resource, null, fields, from, null))
                }
                if (sample != "missing") {
                    val name = if (sample == "long") "${names[track]} 長い夜・수평선 · A very long recording title ".repeat(4) else names[track]
                    val artist = when (sample) {
                        "collaboration" -> "${artists[track]}/${artists[(track + 1) % artists.size]}"
                        "long" -> "${artists[track]} · Música do horizonte · 夜の楽団 ".repeat(3)
                        else -> artists[track]
                    }
                    addEvent("track.snapshot", start,
                        mapOf("title" to name, "artistsRaw" to artist, "album" to "唱片 ${track / 2 + 1}"))
                }
                addEvent("play.open", start)
                addEvent("play.interval", end,
                    mapOf("elapsedMs" to "$duration", "fromPositionMs" to "0", "toPositionMs" to "$duration"), start.toEpochMilli())
                addEvent("play.close", end)
            }
        }
    }
}
