@file:OptIn(com.moriafly.salt.ui.UnstableSaltUiApi::class)

package dev.gaboron.echo.sidebar

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.currentComposer
import androidx.compose.ui.Modifier
import com.moriafly.salt.ui.screen.BasicScreenStyle
import kotlin.reflect.KClass

/** Uses a dedicated route key to open reports through the host navigation. */
internal class ReportNavigation(
    loader: ClassLoader,
    routeType: Class<*>,
    navigatorType: Class<*>,
    pluginId: String,
    screenOwner: Class<*>
) : io.github.gaboron.spwhooks.navigation.EntryBindings(loader, routeType, navigatorType) {
    private val reportsRoute = configPage("$pluginId/reports")
    private var nativeContent: (@Composable (Any) -> Unit)? = null
    private var decoratedContent: (@Composable (Any) -> Unit)? = null
    private val hostScreen = io.github.gaboron.spwhooks.navigation.basicScreen(screenOwner)

    fun isOpen(navigator: Any): Boolean = currentRoute(navigator) == reportsRoute

    fun open(navigator: Any) {
        // A plugin can replace the visible page while the host still has Echo on top of its stack.
        // Let navigation hooks handle the click even then. The host already ignores duplicate routes.
        navigate.invoke(navigator, reportsRoute)
    }

    fun leave(navigator: Any) {
        if (isOpen(navigator)) {
            back.invoke(navigator)
        }
    }

    private fun currentRoute(navigator: Any): Any? = (backStack.invoke(navigator) as List<*>).lastOrNull()

    fun bindEntry(scope: Any, enabled: () -> Boolean, screen: @Composable () -> Unit) {
        @Suppress("UNCHECKED_CAST")
        val entries = classProviders.get(scope) as MutableMap<KClass<*>, Any>
        val type = configRoute.kotlin
        val registered = entries.getValue(type)
        // Compose callbacks may implement several arities. Use the JVM interface check.
        val original = contentType.cast(getContent.invoke(registered))
        if (nativeContent !== original) {
            decoratedContent = { key -> if (key == reportsRoute && enabled()) screen() else original(key) }
            nativeContent = original
        }
        entries[type] = copyProvider.invoke(
            registered, type, contentKey.invoke(registered), metadata.invoke(registered), decoratedContent
        )
    }

    @Composable
    fun Screen(content: @Composable BoxScope.(PaddingValues) -> Unit) {
        // The native navigation entry supplies the window material, back action and transitions.
        val hostDefaults = 0b01111011
        hostScreen.invoke(null, null, null, "Echo", null, null, null, null, content, currentComposer, 0, hostDefaults)
    }
}
