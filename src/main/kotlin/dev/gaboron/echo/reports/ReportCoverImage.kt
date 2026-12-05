@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import dev.gaboron.echo.ReportAssets
import dev.gaboron.echo.reportapi.ReportCoverMotion
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image as SkiaImage
import kotlin.math.roundToInt

internal class ReportCoverImage(
    private val assets: ReportAssets,
    private val readMotion: suspend () -> ReportCoverMotion?,
) {
    private val cover = lazy { loadArtwork { assets.cover() } }

    @Composable
    fun Draw(playMotion: Boolean) {
        val image by produceState<ImageBitmap?>(if (cover.isInitialized()) cover.value else null, this) {
            if (value == null) value = withContext(Dispatchers.IO) { cover.value }
        }
        val bitmap = image
        if (bitmap == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(assets.title(), style = SaltTheme.textStyles.largeTitle)
            }
            return
        }
        val motion = assets.motion()
        val moving = when {
            !playMotion || !LocalWindowInfo.current.isWindowFocused -> Modifier
            assets.hasCoverProgram() -> ProgrammedMotion()
            motion != null -> MotionSheet(assets, motion)
            else -> Modifier
        }
        Image(bitmap, contentDescription = null, modifier = Modifier.fillMaxSize().then(moving), contentScale = ContentScale.Crop)
    }

    @Composable
    private fun ProgrammedMotion(): Modifier {
        val motion by produceState<ReportCoverMotion?>(null, this) { value = readMotion() }
        return motion?.Overlay() ?: Modifier
    }
}

@Composable
private fun MotionSheet(assets: ReportAssets, motion: ReportAssets.Motion): Modifier {
    val sheet by produceState<ImageBitmap?>(null, assets) {
        value = withContext(Dispatchers.IO) { loadArtwork { assets.motionSheet() } }
    }
    val bitmap = sheet ?: return Modifier
    val rows = (motion.frames() + motion.columns() - 1) / motion.columns()
    val width = bitmap.width / motion.columns()
    val height = bitmap.height / rows
    if (height <= 0 || width <= 0 || bitmap.width % motion.columns() != 0 || bitmap.height % rows != 0
        || width * 16 != height * 9) return Modifier
    val frame = remember(assets) { mutableIntStateOf(-1) }
    LaunchedEffect(assets) {
        while (isActive) {
            val scale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
            if (scale == 0f) break
            frame.intValue = (frame.intValue + 1) % motion.frames()
            delay((motion.frameMillis() * scale).toLong().coerceAtLeast(1L))
        }
    }
    return Modifier.drawWithContent {
        drawContent()
        val index = frame.intValue
        if (index >= 0) {
            drawImage(
                bitmap,
                srcOffset = IntOffset(index % motion.columns() * width, index / motion.columns() * height),
                srcSize = IntSize(width, height),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
            )
        }
    }
}

internal fun loadArtwork(bytes: () -> ByteArray): ImageBitmap? {
    return try {
        val image = SkiaImage.makeFromEncoded(bytes())
        image.use {
            if (image.width > 4096 || image.height > 4096 || image.width.toLong() * image.height > 12_000_000) null
            else image.toComposeImageBitmap()
        }
    } catch (failure: IOException) {
        null
    } catch (failure: IllegalArgumentException) {
        null
    } catch (failure: IllegalStateException) {
        null
    }
}
