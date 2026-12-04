package example.echo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import dev.gaboron.echo.reportapi.ReportInput
import dev.gaboron.echo.reportapi.ReportPage
import dev.gaboron.echo.reportapi.ReportProgram

class ExampleReport : ReportProgram {
    override fun calculate(input: ReportInput): ByteArray {
        val from = input.start().atStartOfDay(input.calendarZone()).toInstant().toEpochMilli()
        val until = input.end().atStartOfDay(input.calendarZone()).toInstant().toEpochMilli()
        var starts = 0
        input.readEvents({ event ->
            if (event.type() == "play.start" && event.utcMillis() >= from && event.utcMillis() < until) {
                starts++
            }
        }, { })
        return starts.toString().encodeToByteArray()
    }

    override fun pages(result: ByteArray): List<ReportPage> {
        val starts = result.decodeToString()
        return listOf(ReportPage {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                BasicText("周期内记录到 $starts 次播放开始", style = TextStyle(color = Color(0xFFCC8855)))
            }
        })
    }
}
