package dev.gaboron.echo.sidebar

/** Two observed SPW 1.20.0 builds use different obfuscated names for the same UI. */
internal class SidebarSymbols private constructor(
    val routeItem: Class<*>,
    val rowOwner: Class<*>,
    val rowCaller: Class<*>,
    val navigationShell: Class<*>,
    val layout: Class<*>,
    val metrics: Class<*>,
    val screen: Class<*>
) {
    companion object {
        fun resolve(loader: ClassLoader): SidebarSymbols {
            fun load(name: String) = loader.loadClass("androidx.compose.ui.$name")
            fun current() = SidebarSymbols(
                load("\u02ad\$\u052a"), load("\u09dd"), load("\u09dd\$\u052f"), load("\u01bc"),
                load("\u060b"), load("\u0765"), load("\u062b")
            )
            fun previous() = SidebarSymbols(
                load("\u07ea\$\u052a"), load("\u0765"), load("\u0765\$\u052f"), load("\u1001"),
                load("\u06c9"), load("\u02ad"), load("\u0169")
            )
            return try {
                current()
            } catch (failure: ClassNotFoundException) {
                try {
                    previous()
                } catch (previous: ClassNotFoundException) {
                    failure.addSuppressed(previous)
                    throw failure
                }
            }
        }
    }
}
