@file:OptIn(
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class
)

package dev.gaboron.echo.sidebar

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.currentComposer
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.SaltTheme
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle
import java.lang.reflect.Method

class EchoSidebar private constructor(private val host: SidebarBindings) : AutoCloseable {
    private var registration: HookHandle? = null
    @Volatile private var closed = false

    private fun register() {
        registration = WorkshopApi.hookRegistrar.afterComposable(
            className = host.routeRow.declaringClass.name,
            methodName = host.routeRow.name,
            inClass = host.rowCaller.name,
            parameterTypes = listOf(host.routeRow.parameterTypes[0].name)
        ) { call ->
            if (!closed && host.isSettings(call.arguments.firstOrNull())) {
                SidebarEntry()
            }
        }
    }

    @Composable
    private fun SidebarEntry() {
        val navigator = host.navigator.current
        val selected = host.isModManagementOpen(navigator)
        val click = Modifier.clickable(role = Role.Button) {
            if (!closed && !host.isModManagementOpen(navigator)) {
                host.openModManagement(navigator)
            }
        }
        val icon: @Composable BoxScope.() -> Unit = {
            Icon(
                imageVector = EchoMark,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = SaltTheme.colors.text
            )
        }
        host.row("Echo", selected, click, icon, currentComposer)
    }

    override fun close() {
        closed = true
        try {
            registration?.close()
        } catch (failure: Exception) {
            LOG.log(System.Logger.Level.WARNING, "Could not remove Echo sidebar entry", failure)
        } finally {
            registration = null
        }
    }

    companion object {
        private val LOG = System.getLogger(EchoSidebar::class.java.name)

        @JvmStatic
        fun install(spwVersion: String): EchoSidebar? {
            if (spwVersion != "1.20.0") return null
            return try {
                if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) return null
                EchoSidebar(SidebarBindings(WorkshopApi::class.java.classLoader)).apply { register() }
            } catch (failure: Exception) {
                LOG.log(System.Logger.Level.WARNING, "Echo sidebar is unavailable for this SPW build", failure)
                null
            } catch (failure: LinkageError) {
                LOG.log(System.Logger.Level.WARNING, "Echo sidebar is unavailable for this SPW build", failure)
                null
            }
        }
    }
}

/** SPW 1.20.0 has no public sidebar registration API. Keep its native row and route bindings here. */
internal class SidebarBindings(loader: ClassLoader) {
    private val routeType = loader.loadClass("com.xuncorp.voxzen.ui.navigation.ScreenRoute")
    private val navigatorType = loader.loadClass("com.xuncorp.voxzen.ui.navigation.Navigator")
    private val settings = loader.loadClass("${routeType.name}\$Settings").getField("INSTANCE").get(null)
    private val modManagement = loader.loadClass("${routeType.name}\$ModManagement").getField("INSTANCE").get(null)
    private val routeItem = loader.loadClass("androidx.compose.ui.\u07ea\$\u052a")
    private val getRoute = routeItem.getMethod("\u0528").also { check(it.returnType == routeType) }
    private val navigate = navigatorType.getMethod("navigate", routeType)
    private val backStack = navigatorType.getMethod("getNavBackStack")

    val rowCaller: Class<*> = loader.loadClass("androidx.compose.ui.\u0765\$\u052f")
    val routeRow: Method = loader.loadClass("androidx.compose.ui.\u0765")
        .getMethod("\u037f", routeItem, Composer::class.java, Int::class.javaPrimitiveType)

    @Suppress("UNCHECKED_CAST")
    val navigator = loader.loadClass("com.xuncorp.voxzen.ui.navigation.AppNavigationKt")
        .getMethod("getLocalNavigator").invoke(null) as CompositionLocal<Any>

    private val layout = loader.loadClass("androidx.compose.ui.\u06c9").getMethod(
        "\u037f", String::class.java, Boolean::class.javaPrimitiveType, Modifier::class.java,
        Boolean::class.javaPrimitiveType, Modifier::class.java, Color::class.java,
        loader.loadClass("androidx.compose.ui.\u02ad"), Function3::class.java, Composer::class.java,
        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )

    fun isSettings(item: Any?): Boolean = routeItem.isInstance(item) && getRoute.invoke(item) === settings

    fun isModManagementOpen(navigator: Any): Boolean =
        (backStack.invoke(navigator) as List<*>).lastOrNull() === modManagement

    fun openModManagement(navigator: Any) {
        navigate.invoke(navigator, modManagement)
    }

    fun row(
        title: String,
        selected: Boolean,
        interaction: Modifier,
        icon: @Composable BoxScope.() -> Unit,
        composer: Composer
    ) {
        // Use the host defaults for the outer modifier, indentation, color and platform metrics.
        val nativeDefaults = (1 shl 2) or (1 shl 3) or (1 shl 5) or (1 shl 6)
        layout.invoke(null, title, selected, null, false, interaction, null, null, icon, composer, 0, nativeDefaults)
    }
}

private val EchoMark = ImageVector.Builder("Echo", 20.dp, 20.dp, 20f, 20f).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(3f, 8f)
        horizontalLineTo(5f)
        verticalLineTo(12f)
        horizontalLineTo(3f)
        close()
        moveTo(7f, 4f)
        horizontalLineTo(9f)
        verticalLineTo(16f)
        horizontalLineTo(7f)
        close()
        moveTo(11f, 6f)
        horizontalLineTo(13f)
        verticalLineTo(14f)
        horizontalLineTo(11f)
        close()
        moveTo(15f, 8f)
        horizontalLineTo(17f)
        verticalLineTo(12f)
        horizontalLineTo(15f)
        close()
    }
}.build()
