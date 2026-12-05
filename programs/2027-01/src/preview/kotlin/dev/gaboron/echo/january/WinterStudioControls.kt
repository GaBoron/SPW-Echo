package dev.gaboron.echo.january

import com.google.gson.GsonBuilder
import dev.gaboron.echo.previewapi.PreviewNumber
import dev.gaboron.echo.previewapi.PreviewResultEditor
import dev.gaboron.echo.previewapi.PreviewScenario
import dev.gaboron.echo.previewapi.ReportPreviewControls

class WinterStudioControls : ReportPreviewControls {
    private val json = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()

    override fun numbers(pageIndex: Int, result: ByteArray): List<PreviewNumber> = emptyList()

    override fun editor(pageIndex: Int, result: ByteArray): PreviewResultEditor {
        val original = WinterListening.decode(result)
        return PreviewResultEditor("当期统计结果 · JSON", json.toJson(original)) { source ->
            val value = requireNotNull(json.fromJson(source, WinterListening::class.java))
            require(value.days.size == 31 && value.hours.size == 24 && (value.days + value.hours).all { it >= 0 })
            require(value.songs.size <= 5 && value.artists.size <= 5 && value.coverKeys.size <= 5 && value.artistKeys.size <= 5)
            require(value.coverKeys.all { it.size <= 4 })
            require(value.songCount >= 0 && value.artistCount >= 0 && value.albumCount >= 0)
            require(value.songs.all { it.millis >= 0 && it.plays >= 0 } && value.artists.all { it.millis >= 0 })
            value.encode()
        }
    }

    override fun scenarios() = listOf(
        PreviewScenario("no-listening", "空白画册", listOf(2, 3, 4, 5, 7),
            listOf("暂无收听", "缺少榜首", "空榜单", "日晷静候"), sample = "empty", pictureMode = "none"),
        PreviewScenario("one-track", "只听一首", listOf(3, 4, 5, 6), listOf("单曲", "单艺人", "榜单不足"), sample = "sparse"),
        PreviewScenario("credits", "合作署名与无图", listOf(3, 4, 5, 6),
            listOf("合作艺人拆分", "封面与头像缺图替代"), sample = "collaboration", pictureMode = "none"),
        PreviewScenario("portraits", "唱片封面和头像", listOf(3, 4, 5),
            listOf("唱片封面嵌入", "榜单图片", "橘形肖像裁切"), pictureMode = "all"),
        PreviewScenario("mixed", "部分图片缺失", listOf(3, 4, 5), listOf("同页图片与占位并存"), pictureMode = "partial"),
        clock("deep-night", "深夜文案", 2),
        clock("morning", "晨间文案", 8),
        clock("midday", "日间文案", 13),
        clock("dusk", "黄昏文案", 18),
        clock("late", "夜间文案", 22)
    )

    private fun clock(id: String, label: String, hour: Int) = PreviewScenario(
        id, label, listOf(7), listOf(label), editResult = { bytes ->
            val result = WinterListening.decode(bytes)
            result.copy(hours = List(24) { if (it == hour) result.totalMillis else 0 }).encode()
        }
    )
}
