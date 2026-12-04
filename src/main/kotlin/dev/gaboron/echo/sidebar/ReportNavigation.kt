@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.sidebar

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.currentComposer
import androidx.compose.ui.Modifier
import com.moriafly.salt.ui.screen.BasicScreenStyle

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
    private val backStack = navigatorType.getMethod("getNavBackStack")

    private val entryProvider = loader.loadClass("androidx.navigation3.runtime.EntryProviderScope")
    val entryFactory = entryProvider.getDeclaredMethod("build\$lambda\$0", entryProvider, Any::class.java)
    private val entry = loader.loadClass("androidx.navigation3.runtime.NavEntry")
    private val entryWithContent = entry.getConstructor(
        entry, Function3::class.java
    )
    private val hostScreen = loader.loadClass("androidx.compose.ui.\u0169").getMethod(
        "\u037f", Modifier::class.java, Function2::class.java, String::class.java, String::class.java,
        Function2::class.java, Function4::class.java, BasicScreenStyle::class.java, Function4::class.java,
        Composer::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )

    fun owns(key: Any?): Boolean = route == key || legacyRoute == key

    fun isOpen(navigator: Any): Boolean = owns(currentRoute(navigator))

    fun open(navigator: Any) {
        val current = currentRoute(navigator)
        if (current == legacyRoute) {
            replace.invoke(navigator, route)
        } else if (current != route) {
            navigate.invoke(navigator, route)
        }
    }

    private fun currentRoute(navigator: Any): Any? = (backStack.invoke(navigator) as List<*>).lastOrNull()

    // The registry skips replacing a Composable call with default arguments. Bind content at entry creation instead.
    fun withContent(original: Any, content: @Composable (Any) -> Unit): Any =
        entryWithContent.newInstance(original, content)

    @Composable
    fun Screen(content: @Composable BoxScope.(PaddingValues) -> Unit) {
        // Preserve the host's back button, player insets, and screen material.
        val hostDefaults = 0b01111011
        hostScreen.invoke(null, null, null, "Echo", null, null, null, null, content, currentComposer, 0, hostDefaults)
    }
}
