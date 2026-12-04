@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.reports

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.SubcomposeLayout
import com.moriafly.salt.ui.Text
import dev.gaboron.echo.reportapi.ReportPage as EditionPage

internal fun programPage(page: EditionPage): ReportPage = { CompiledReportPage(page) }

private class PageState(var failed: Boolean = false)

@Composable
private fun CompiledReportPage(page: EditionPage) {
    val state = remember(page) { PageState() }
    SubcomposeLayout(Modifier.fillMaxSize()) { constraints ->
        // Subcomposition keeps an exception on first composition or measurement local to this page.
        val content = if (state.failed) null else try {
            subcompose("body") { Box(Modifier.fillMaxSize()) { page.Content() } }.single().measure(constraints)
        } catch (failure: Throwable) {
            if (failure !is Exception && failure !is LinkageError && failure !is AssertionError) throw failure
            state.failed = true
            System.getLogger("dev.gaboron.echo.reports").log(System.Logger.Level.WARNING,
                "Could not render Echo report page", failure)
            null
        }
        val placeable = content ?: subcompose("error") { ReportBodyUnavailable() }.single().measure(constraints)
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }
}

@Composable
internal fun ReportBodyUnavailable() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text("报告正文暂时无法打开")
    }
}
