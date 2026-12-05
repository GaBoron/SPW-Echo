@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.moriafly.salt.ui.SaltConfigs
import com.moriafly.salt.ui.SaltTheme
import dev.gaboron.echo.reportapi.LocalReportPageEntrance
import dev.gaboron.echo.reports.loadArtwork
import dev.gaboron.echo.reportapi.ReportPage
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.Image as SkiaImage

internal data class StudioSize(val width: Int = 540, val height: Int = 960) {
    init { require(width in 100..2160 && height in 100..3840) { "预览尺寸超出范围。" } }
    override fun toString() = "${width}x$height"

    companion object {
        fun parse(value: String): StudioSize {
            val parts = value.lowercase().split('x')
            require(parts.size == 2) { "尺寸使用 宽x高，例如 540x960。" }
            return StudioSize(parts[0].toInt(), parts[1].toInt())
        }
    }
}

internal fun LoadedEdition.pageIds(pages: List<ReportPage>): List<String> = buildList {
    add("cover")
    if (assets.hasMotion()) add("motion")
    addAll((1..pages.size).map(Int::toString))
}

internal class StudioRenderer(
    private val report: LoadedEdition,
    private val pages: List<ReportPage>,
    private val page: String,
    private val size: StudioSize,
    private val settled: Boolean
) : AutoCloseable {
    private val time = mutableLongStateOf(0)
    private var rendered = -1L
    private var scene = prepare()

    private fun prepare(): ImageComposeScene {
        require(page in report.pageIds(pages)) { "期号 ${report.edition.id()} 没有页面 $page。" }
        val cover = if (page in setOf("cover", "motion")) {
            checkNotNull(loadArtwork { report.assets.cover() }) { "封面图片无法解码。" }
        } else null
        val movingCover = page == "motion" && !settled
        val overlay = if (movingCover) report.motion() else null
        val sheetSpec = if (movingCover) report.assets.motion() else null
        val sheet = sheetSpec?.let { checkNotNull(loadArtwork { report.assets.motionSheet() }) { "动态封面帧图无法解码。" } }
        val spriteRows = sheetSpec?.let { (it.frames() + it.columns() - 1) / it.columns() } ?: 0
        if (sheet != null) {
            require(sheet.width % sheetSpec.columns() == 0 && sheet.height % spriteRows == 0 &&
                sheet.width / sheetSpec.columns() * 16 == sheet.height / spriteRows * 9) { "动态帧图布局无效。" }
        }
        val index = page.toIntOrNull()?.minus(1) ?: -1
        val body = pages.getOrNull(index)
        val context = Dispatchers.Unconfined + CoroutineName("echo-studio-seed:1")
        return ImageComposeScene(size.width, size.height, coroutineContext = if (settled) context + InstantMotion else context) {
            SaltTheme(configs = SaltConfigs.default().copy(isDarkTheme = true)) {
                CompositionLocalProvider(LocalReportPageEntrance provides !settled) {
                    Box(Modifier.fillMaxSize().background(SaltTheme.colors.popup), contentAlignment = Alignment.Center) {
                        if (cover != null) {
                            val motion = when {
                                overlay != null -> overlay.Overlay()
                                sheet != null -> Modifier.drawWithContent {
                                    drawContent()
                                    val frame = (time.longValue / sheetSpec.frameMillis() % sheetSpec.frames()).toInt()
                                    val width = sheet.width / sheetSpec.columns()
                                    val height = sheet.height / spriteRows
                                    drawImage(sheet,
                                        srcOffset = IntOffset(frame % sheetSpec.columns() * width, frame / sheetSpec.columns() * height),
                                        srcSize = IntSize(width, height),
                                        dstSize = IntSize(this.size.width.toInt(), this.size.height.toInt()))
                                }
                                else -> Modifier
                            }
                            Image(cover, null, Modifier.fillMaxSize().then(motion), contentScale = ContentScale.Crop)
                        } else {
                            // Render the actual ReportPage. Let failures surface to Studio instead of drawing a placeholder.
                            checkNotNull(body).Content()
                        }
                    }
                }
            }
        }
    }

    private fun frame(millis: Long): SkiaImage {
        require(millis in 0..120_000L) { "动画位置须在 0–120 秒内。" }
        if (millis < rendered) {
            scene.close()
            time.longValue = 0
            scene = prepare()
            rendered = -1
        }
        var current = rendered.coerceAtLeast(0)
        if (rendered < 0) scene.render(0L).close()
        if (!settled) {
            while (current + 16 < millis) {
                current += 16
                time.longValue = current
                scene.render(current * 1_000_000).close()
            }
        }
        rendered = millis
        time.longValue = millis
        return scene.render(millis * 1_000_000)
    }

    fun bitmap(millis: Long): ImageBitmap = frame(millis).use { it.toComposeImageBitmap() }

    fun png(millis: Long): ByteArray = frame(millis).use { image ->
        checkNotNull(image.encodeToData()).use { it.bytes }
    }

    override fun close() = scene.close()
}

private object InstantMotion : MotionDurationScale {
    override val scaleFactor: Float = 0f
}

internal fun renderPng(report: LoadedEdition, pages: List<ReportPage>, page: String, size: StudioSize, time: Long?) =
    StudioRenderer(report, pages, page, size, time == null).use { it.png(time ?: 0) }
