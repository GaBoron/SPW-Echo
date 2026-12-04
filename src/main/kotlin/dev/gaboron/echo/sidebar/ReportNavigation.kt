@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.currentComposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import com.moriafly.salt.ui.SaltTheme
import com.moriafly.salt.ui.screen.BasicScreenDefaults
import com.moriafly.salt.ui.screen.BasicScreenStyle
import dev.gaboron.echo.CaptureStatus
import dev.gaboron.echo.reports.ReportsHome
import java.util.function.Supplier

/** Owns just Echo's instance of the host's serializable mod route. */
internal class ReportNavigation(
    loader: ClassLoader,
    routeType: Class<*>,
    navigatorType: Class<*>,
    pluginId: String
) {
    private val configRoute = loader.loadClass("${routeType.name}\$ModConfigContent")
    private val routeConstructor = configRoute.getConstructor(String::class.java)
    private val legacyRoute = routeConstructor.newInstance(pluginId)
    private val route = routeConstructor.newInstance("$pluginId/reports")
    private val navigate = navigatorType.getMethod("navigate", routeType)
    private val replace = navigatorType.getMethod("replace", routeType)
    private val back = navigatorType.getMethod("back")
    private val backStack = navigatorType.getMethod("getNavBackStack")
    private val hostScreen = loader.loadClass("androidx.compose.ui.\u0169").getMethod(
        "\u037f", Modifier::class.java, Function2::class.java, String::class.java, String::class.java,
        Function2::class.java, Function4::class.java, BasicScreenStyle::class.java, Function4::class.java,
        Composer::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )

    fun isOpen(navigator: Any): Boolean = currentRoute(navigator).let { it == route || it == legacyRoute }

    fun open(navigator: Any) {
        val current = currentRoute(navigator)
        if (current == legacyRoute) {
            replace.invoke(navigator, route)
        } else if (current != route) {
            navigate.invoke(navigator, route)
        }
    }

    private fun currentRoute(navigator: Any): Any? = (backStack.invoke(navigator) as List<*>).lastOrNull()

    @Composable
    fun Screen(navigator: Any, captureStatus: Supplier<CaptureStatus>) {
        // The host may retain its default configuration entry. Draw Echo in the same main viewport
        // from the navigation composition, leaving the real back stack and player chrome in place.
        Box(
            Modifier.fillMaxSize().background(SaltTheme.colors.background.copy(alpha = 1f))
                .pointerInput(Unit) {
                    // Keep clicks in empty areas from hitting the host content underneath.
                    awaitPointerEventScope {
                        while (true) awaitPointerEvent()
                    }
                }
        ) {
            val action: @Composable () -> Unit = {
                BasicScreenDefaults.BackButton(onBack = { if (isOpen(navigator)) back.invoke(navigator) })
            }
            val content: @Composable BoxScope.(PaddingValues) -> Unit = { padding ->
                ReportsHome(captureStatus, padding)
            }
            // Supply our own back action because this layer is composed outside the host route.
            val hostDefaults = 0b01111001
            hostScreen.invoke(null, null, action, "Echo", null, null, null, null, content, currentComposer, 0, hostDefaults)
        }
    }
}
