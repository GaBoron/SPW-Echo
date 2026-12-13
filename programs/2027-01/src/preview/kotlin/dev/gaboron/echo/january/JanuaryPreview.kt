package dev.gaboron.echo.january

import dev.gaboron.echo.previewapi.PreviewData
import dev.gaboron.echo.previewapi.ReportPreview
import dev.gaboron.echo.reportapi.ReportInput

/** Editor-only fixture. The release archive does not contain preview.jar. */
class JanuaryPreview : ReportPreview {
    override fun titles() = listOf("一月，听了", "新年听的第一首", "听歌日历", "月底又听见", "最多天听到的专辑", "二月见。")

    override fun typical(period: ReportInput): PreviewData {
        val minutes = listOf(32, 45, 50, 0, 34, 62, 72, 41, 0, 52, 83, 110, 66, 71, 55, 0,
            82, 115, 88, 104, 126, 79, 63, 98, 123, 147, 106, 0, 105, 78, 137)
        val example = JanuaryPageData(
            minutes.map { it * 60_000L }, 195,
            JanuaryFirst(1, "00:17", "Merry Christmas Mr. Lawrence", "坂本龍一", 222_000L),
            18, listOf(
                JanuaryRepeat("One Last Kiss", "宇多田ヒカル", 7, 25),
                JanuaryRepeat("ただ君に晴れ", "ヨルシカ", 7, 25),
                JanuaryRepeat("夜に駆ける", "YOASOBI", 3, 25)
            ),
            JanuaryAlbum("BADモード", "宇多田ヒカル", 20, 4, 401 * 60_000L)
        )
        return PreviewData(result = JanuaryListening(example, emptyList()).encode())
    }
}
