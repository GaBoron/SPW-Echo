@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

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

internal class ReportCoverImage(path: String, private val title: String) {
    private val bitmap = lazy {
        // Resolve assets through the Echo class loader, including when decoding on an IO coroutine.
        ReportCoverImage::class.java.getResourceAsStream("editions/$path/cover.webp")
            ?.use { it.readBytes().decodeToImageBitmap() }
    }

    @Composable
    fun Draw() {
        val image by produceState<ImageBitmap?>(if (bitmap.isInitialized()) bitmap.value else null, this) {
            if (value == null) value = withContext(Dispatchers.IO) { bitmap.value }
        }
        val cover = image
        if (cover == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(title, style = SaltTheme.textStyles.largeTitle)
            }
        } else {
            Image(cover, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
