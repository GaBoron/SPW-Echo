@file:OptIn(
    com.xuncorp.spw.workshop.api.UnstableSpwWorkshopApi::class,
    com.moriafly.salt.ui.UnstableSaltUiApi::class
)

package dev.gaboron.echo.sidebar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composer
import androidx.compose.runtime.CompositionLocal
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.moriafly.salt.ui.Icon
import com.moriafly.salt.ui.Text
import com.xuncorp.spw.workshop.api.PluginPermission
import com.xuncorp.spw.workshop.api.WorkshopApi
import com.xuncorp.spw.workshop.api.hook.HookHandle
import com.xuncorp.spw.workshop.api.hook.MethodHook
import com.xuncorp.spw.workshop.api.hook.MethodHookParam
import dev.gaboron.echo.CaptureStatus
import dev.gaboron.echo.ReportService
import dev.gaboron.echo.reports.ReportsHome
import dev.gaboron.echo.reports.rememberReportCollection
import org.jetbrains.compose.resources.decodeToSvgPainter
import java.lang.reflect.Method
import java.nio.file.Path
import java.util.function.Supplier

class EchoSidebar private constructor(
    private val host: SidebarBindings,
    private val privacy: PrivacyNotice,
    private val captureStatus: Supplier<CaptureStatus>,
    private val reportService: ReportService
) : AutoCloseable {
    private val registrations = ArrayList<HookHandle>(3)
    private var opening by mutableStateOf<Opening?>(null)
    private var privacyRead by mutableStateOf(false)
    @Volatile private var closed = false

    private fun register() {
        val reports = host.reports
        val builder = reports.entryBuilder
        val reportPage: @Composable () -> Unit = { ReportPage() }
        registrations += WorkshopApi.hookRegistrar.hookMethod(
            className = builder.declaringClass.name,
            methodName = builder.name,
            parameterTypes = builder.parameterTypes.map { it.name },
            callback = object : MethodHook() {
                override fun after(call: MethodHookParam) {
                    if (!closed && call.throwable == null) {
                        reports.bindEntry(call.args[0]!!, { !closed }, reportPage)
                    }
                }
            }
        )
        registrations += WorkshopApi.hookRegistrar.afterComposable(
            className = host.navigationView.declaringClass.name,
            methodName = host.navigationView.name,
            inClass = host.navigationShell.name,
            parameterTypes = emptyList()
        ) {
            val request = opening
            if (!closed && request != null) {
                key(request) {
                    PrivacyDialog(
                        privacy,
                        dismiss = { if (opening === request) opening = null },
                        proceed = {
                            if (!closed && opening === request) {
                                opening = null
                                privacyRead = true
                                reports.open(request.navigator)
                            }
                        }
                    )
                }
            }
        }
        registrations += WorkshopApi.hookRegistrar.afterComposable(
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
    private fun ReportPage() {
        val navigator = host.navigator.current
        host.reports.Screen { padding ->
            if (privacyRead) {
                ReportsHome(captureStatus, reportService, host.reports.isOpen(navigator), padding)
            } else {
                // SPW can restore this destination before the user clicks the sidebar.
                LaunchedEffect(navigator) {
                    if (!closed && opening == null && host.reports.isOpen(navigator)) {
                        opening = Opening(navigator)
                    }
                }
            }
        }
    }

    @Composable
    private fun SidebarEntry() {
        val navigator = host.navigator.current
        val selected = host.reports.isOpen(navigator)
        val collection by rememberReportCollection(reportService)
        val hasNew = collection.unread().isNotEmpty() && !(selected && privacyRead)
        val click = Modifier
            .semantics { if (hasNew) stateDescription = "有新报告" }
            .clickable(role = Role.Button) {
                if (!closed && opening == null) {
                    if (privacyRead) host.reports.open(navigator) else opening = Opening(navigator)
                }
            }
        val icon: @Composable BoxScope.() -> Unit = {
            val density = LocalDensity.current
            val mark = remember(density) {
                EchoSidebar::class.java.getResourceAsStream("echo-sidebar.svg")?.use {
                    it.readBytes().decodeToSvgPainter(density)
                }
            }
            if (mark != null) {
                Icon(
                    painter = mark,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = Color.Unspecified
                )
            }
        }
        Box {
            host.row("Echo", selected, click, icon, currentComposer)
            if (hasNew) {
                Text(
                    "NEW",
                    Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)
                        .background(Color(0xFFB42338), CircleShape)
                        .padding(horizontal = 5.dp, vertical = 2.dp),
                    color = Color.White,
                    fontSize = 9.sp,
                    lineHeight = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }

    override fun close() {
        closed = true
        opening = null
        privacyRead = false
        for (handle in registrations.asReversed()) {
            try {
                handle.close()
            } catch (failure: Exception) {
                LOG.log(System.Logger.Level.WARNING, "Could not remove an Echo navigation hook", failure)
            }
        }
        registrations.clear()
    }

    private class Opening(val navigator: Any)

    companion object {
        private val LOG = System.getLogger(EchoSidebar::class.java.name)

        @JvmStatic
        fun install(
            spwVersion: String,
            pluginId: String,
            dataDirectory: Path,
            captureStatus: Supplier<CaptureStatus>,
            reportService: ReportService
        ): EchoSidebar? {
            if (spwVersion != "1.20.0") return null
            return try {
                if (!WorkshopApi.manager.isPermissionGranted(PluginPermission.CLASS_TRANSFORM)) return null
                val sidebar = EchoSidebar(
                    SidebarBindings(WorkshopApi::class.java.classLoader, pluginId),
                    PrivacyNotice(dataDirectory),
                    captureStatus,
                    reportService
                )
                try {
                    sidebar.register()
                    sidebar
                } catch (failure: Exception) {
                    sidebar.close()
                    throw failure
                } catch (failure: LinkageError) {
                    sidebar.close()
                    throw failure
                }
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
internal class SidebarBindings(loader: ClassLoader, pluginId: String) {
    private val routeType = loader.loadClass("com.xuncorp.voxzen.ui.navigation.ScreenRoute")
    private val navigatorType = loader.loadClass("com.xuncorp.voxzen.ui.navigation.Navigator")
    private val settings = loader.loadClass("${routeType.name}\$Settings").getField("INSTANCE").get(null)
    private val routeItem = loader.loadClass("androidx.compose.ui.\u07ea\$\u052a")
    private val getRoute = routeItem.getMethod("\u0528").also { check(it.returnType == routeType) }
    val reports = ReportNavigation(loader, routeType, navigatorType, pluginId)

    val rowCaller: Class<*> = loader.loadClass("androidx.compose.ui.\u0765\$\u052f")
    val routeRow: Method = loader.loadClass("androidx.compose.ui.\u0765")
        .getMethod("\u037f", routeItem, Composer::class.java, Int::class.javaPrimitiveType)
    val navigationShell: Class<*> = loader.loadClass("androidx.compose.ui.\u1001")
    private val navigationOwner = loader.loadClass("com.xuncorp.voxzen.ui.navigation.AppNavigationKt")
    val navigationView: Method = navigationOwner
        .getMethod("AppNavigation", Composer::class.java, Int::class.javaPrimitiveType)

    @Suppress("UNCHECKED_CAST")
    val navigator = navigationOwner.getMethod("getLocalNavigator").invoke(null) as CompositionLocal<Any>

    private val layout = loader.loadClass("androidx.compose.ui.\u06c9").getMethod(
        "\u037f", String::class.java, Boolean::class.javaPrimitiveType, Modifier::class.java,
        Boolean::class.javaPrimitiveType, Modifier::class.java, Color::class.java,
        loader.loadClass("androidx.compose.ui.\u02ad"), Function3::class.java, Composer::class.java,
        Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
    )

    fun isSettings(item: Any?): Boolean = routeItem.isInstance(item) && getRoute.invoke(item) === settings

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
