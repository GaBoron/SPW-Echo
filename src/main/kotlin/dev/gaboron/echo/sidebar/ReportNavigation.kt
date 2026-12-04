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
    private val route = configRoute.getConstructor(String::class.java).newInstance(pluginId)
    private val navigate = navigatorType.getMethod("navigate", routeType)
    private val backStack = navigatorType.getMethod("getNavBackStack")

    val configCaller: Class<*> = loader.loadClass(
        "com.xuncorp.voxzen.ui.navigation.ComposableSingletons\$AppNavigation_desktopKt"
    )
    val configView = loader.loadClass("androidx.compose.ui.\u054b").getMethod(
        "\u037f", configRoute, loader.loadClass("androidx.compose.ui.\u0843"), Composer::class.java,
        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )
    private val hostScreen = loader.loadClass("androidx.compose.ui.\u0169").getMethod(
        "\u037f", Modifier::class.java, Function2::class.java, String::class.java, String::class.java,
        Function2::class.java, Function4::class.java, BasicScreenStyle::class.java, Function4::class.java,
        Composer::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )

    fun owns(key: Any?): Boolean = route == key

    fun isOpen(navigator: Any): Boolean = owns((backStack.invoke(navigator) as List<*>).lastOrNull())

    fun open(navigator: Any) {
        if (!isOpen(navigator)) navigate.invoke(navigator, route)
    }

    @Composable
    fun ConfigScreen(key: Any?) {
        // The intercepted native call uses the default view model argument.
        configView.invoke(null, key, null, currentComposer, 0, 1 shl 1)
    }

    @Composable
    fun Screen(content: @Composable BoxScope.(PaddingValues) -> Unit) {
        // Preserve the host's back button, player insets, and screen material.
        val hostDefaults = 0b01111011
        hostScreen.invoke(null, null, null, "Echo", null, null, null, null, content, currentComposer, 0, hostDefaults)
    }
}
