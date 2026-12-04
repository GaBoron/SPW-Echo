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
    private val entryScope = loader.loadClass("androidx.navigation3.runtime.EntryProviderScope")
    val entryBuilder = loader.loadClass("com.xuncorp.voxzen.ui.navigation.AppNavigation_desktopKt")
        .getMethod("appNavigationBuilder", entryScope)
    private val classProviders = entryScope.getDeclaredField("clazzProviders").apply { isAccessible = true }
    private val provider = loader.loadClass("androidx.navigation3.runtime.EntryClassProvider")
    private val contentKey = provider.getDeclaredMethod("getClazzContentKey").apply { isAccessible = true }
    private val metadata = provider.getDeclaredMethod("getMetadata").apply { isAccessible = true }
    @Suppress("UNCHECKED_CAST")
    private val contentType = Function3::class.java as Class<@Composable (Any) -> Unit>
    private val getContent = provider.getDeclaredMethod("getContent").apply { isAccessible = true }
    private val copyProvider = provider.getDeclaredMethod(
        "copy", KClass::class.java, Function1::class.java, Function1::class.java, Function3::class.java
    ).apply { isAccessible = true }
    private var nativeContent: (@Composable (Any) -> Unit)? = null
    private var decoratedContent: (@Composable (Any) -> Unit)? = null
    private val hostScreen = loader.loadClass("androidx.compose.ui.\u0169").getMethod(
        "\u037f", Modifier::class.java, Function2::class.java, String::class.java, String::class.java,
        Function2::class.java, Function4::class.java, BasicScreenStyle::class.java, Function4::class.java,
        Composer::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )

    private fun owns(key: Any?): Boolean = key == route || key == legacyRoute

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

    fun bindEntry(scope: Any, enabled: () -> Boolean, screen: @Composable () -> Unit) {
        @Suppress("UNCHECKED_CAST")
        val entries = classProviders.get(scope) as MutableMap<KClass<*>, Any>
        val type = configRoute.kotlin
        val registered = entries.getValue(type)
        // Compose callbacks may implement several arities. Use the JVM interface check.
        val original = contentType.cast(getContent.invoke(registered))
        if (nativeContent !== original) {
            decoratedContent = { key -> if (owns(key) && enabled()) screen() else original(key) }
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
