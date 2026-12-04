@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports.editions.month.y2026m12

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.decodeToImageBitmap

internal object December2026 {
    const val period = "2026-12"
    private const val artwork = "/dev/gaboron/echo/reports/editions/month/2026-12/cover.webp"
    private val bitmap = lazy {
        December2026::class.java.getResourceAsStream(artwork)?.use { it.readBytes().decodeToImageBitmap() }
    }

    @Composable
    fun Cover() {
        val image by produceState<ImageBitmap?>(if (bitmap.isInitialized()) bitmap.value else null) {
            if (value == null) value = withContext(Dispatchers.IO) { bitmap.value }
        }
        val cover = image
        if (cover == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("26Dec", style = SaltTheme.textStyles.largeTitle)
            }
        } else {
            Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
