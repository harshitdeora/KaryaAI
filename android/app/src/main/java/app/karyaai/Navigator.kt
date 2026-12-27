package app.karyaai

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface Route {
    data object Home : Route
    data object Setup : Route
    data object Settings : Route
    data object Practice : Route
    data object Photos : Route
    data object Page : Route
    data object Care : Route
    data class Check(val shared: String = "") : Route
}

class Navigator {
    private val _route = MutableStateFlow<Route>(Route.Home)
    val route: StateFlow<Route> = _route

    fun go(route: Route) {
        _route.value = route
    }

    /** Go to one of our screens from anywhere, bringing the app to the front. */
    fun open(context: Context, route: Route) {
        go(route)
        context.startActivity(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT),
        )
    }
}
