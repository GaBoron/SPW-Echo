package dev.gaboron.echo.sidebar

/** Obfuscated SPW 1.21.0 UI bindings for the sidebar row and host screen. */
internal class SidebarSymbols private constructor(
    val routeItem: Class<*>,
    val rowOwner: Class<*>,
    val rowCaller: Class<*>,
    val layout: Class<*>,
    val metrics: Class<*>,
    val screen: Class<*>
) {
    companion object {
        fun resolve(loader: ClassLoader): SidebarSymbols {
            fun load(name: String) = loader.loadClass("androidx.compose.ui.$name")
            return SidebarSymbols(
                load("\u02ad\$\u052a"), load("\u09dd"), load("\u09dd\$\u052f"),
                load("\u060b"), load("\u0765"), load("\u0549")
            )
        }
    }
}
