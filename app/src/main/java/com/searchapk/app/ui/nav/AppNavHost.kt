package com.searchapk.app.ui.nav

import android.os.Build
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.ViewAgenda
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.dropUnlessResumed
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.searchapk.app.AppContainer
import com.searchapk.app.core.AuthState
import com.searchapk.app.core.Provider
import com.searchapk.app.ui.auth.AddProviderScreen
import com.searchapk.app.ui.auth.SignInScreen
import com.searchapk.app.ui.components.AppWordmark
import com.searchapk.app.ui.discover.DiscoverScreen
import com.searchapk.app.ui.home.HomeScreen
import com.searchapk.app.ui.library.LibraryScreen
import com.searchapk.app.ui.settings.SettingsScreen
import com.searchapk.app.ui.theme.AppTheme
import com.searchapk.app.ui.thread.ThreadScreen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull

/** The process-wide [AppContainer]; provided by MainActivity. Screens receive it explicitly as `container`. */
val LocalAppContainer = staticCompositionLocalOf<AppContainer> { error("LocalAppContainer is not provided") }

/** Route names. `thread/{id}` takes a thread id, `add-provider/{provider}` a [Provider] name; everything else is argument-free. */
object Routes {
    const val TABS = "tabs"
    const val HOME = "home"
    const val DISCOVER = "discover"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val THREAD = "thread/{id}"
    const val ADD_PROVIDER = "add-provider/{provider}"
    fun thread(id: String) = "thread/$id"
    fun addProvider(provider: Provider) = "add-provider/${provider.name}"
}

/**
 * Root of the UI: theme from settings, then auth gating.
 * Loading → splash, SignedOut → [SignInScreen], SignedIn → [SignedInNavHost].
 */
@Composable
fun AppNavHost(container: AppContainer) {
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val auth by container.auth.state.collectAsStateWithLifecycle()

    AppTheme(settings.theme) {
        Box {
            // Before Android 9 the first focusable area gets focus as soon as the window does, and a
            // focused text field opens the keyboard. This target takes that focus; it is hidden from
            // accessibility services, and newer Android does not need it.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                Spacer(Modifier.size(1.dp).clearAndSetSemantics {}.focusable())
            }
            Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                // Keyed on the state kind so a session refresh inside SignedIn keeps the nav stack.
                Crossfade(targetState = auth.gate(), animationSpec = tween(220), label = "auth-gate") { gate ->
                    when (gate) {
                        Gate.LOADING -> Splash()
                        Gate.SIGNED_OUT -> SignInScreen(container)
                        Gate.SIGNED_IN -> SignedInNavHost(container)
                    }
                }
            }
        }
    }
}

private enum class Gate { LOADING, SIGNED_OUT, SIGNED_IN }

private fun AuthState.gate(): Gate = when (this) {
    AuthState.Loading -> Gate.LOADING
    AuthState.SignedOut -> Gate.SIGNED_OUT
    is AuthState.SignedIn -> Gate.SIGNED_IN
}

@Composable
private fun Splash() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        AppWordmark(height = 44.dp)
    }
}

/**
 * Outer stack: the tab shell, plus thread, settings and add-provider pushed over it (covering the
 * bottom bar). They are edge-to-edge and handle their own insets.
 */
@Composable
private fun SignedInNavHost(container: AppContainer) {
    val nav = rememberNavController()
    val openThread: (String) -> Unit = { id -> nav.navigate(Routes.thread(id)) { launchSingleTop = true } }
    val openSettings: () -> Unit = { nav.navigate(Routes.SETTINGS) { launchSingleTop = true } }
    val addProvider: (Provider) -> Unit = { provider -> nav.navigate(Routes.addProvider(provider)) { launchSingleTop = true } }

    // Text shared from another app goes to Home, whatever is open; TabShell switches the tab. A sign-in
    // under way is not thrown away for it: the text waits until that screen is left.
    LaunchedEffect(nav) {
        combine(container.sharedQuestion, nav.currentBackStackEntryFlow) { question, entry ->
            question != null && entry.destination.route != Routes.ADD_PROVIDER
        }.collect { goHome -> if (goHome) nav.popBackStack(Routes.TABS, inclusive = false) }
    }

    NavHost(
        navController = nav,
        startDestination = Routes.TABS,
        enterTransition = { slideIntoContainer(SlideDirection.Start, tween(280), initialOffset = { it / 4 }) + fadeIn(tween(280)) },
        exitTransition = { fadeOut(tween(180)) },
        popEnterTransition = { fadeIn(tween(220)) },
        popExitTransition = { slideOutOfContainer(SlideDirection.End, tween(240), targetOffset = { it / 4 }) + fadeOut(tween(200)) },
    ) {
        composable(Routes.TABS) {
            TabShell(container, onOpenThread = openThread, onOpenSettings = openSettings, onAddProvider = addProvider)
        }
        // Back is ignored once the entry stops being resumed (its pop has started), so a quick
        // second tap cannot pop the tab shell as well and leave an empty stack.
        composable(Routes.THREAD, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
            val id = requireNotNull(entry.arguments?.getString("id"))
            ThreadScreen(container, threadId = id, onBack = dropUnlessResumed { nav.popBackStack() }, onOpenThread = openThread)
        }
        composable(Routes.SETTINGS) {
            SettingsScreen(container, onBack = dropUnlessResumed { nav.popBackStack() }, onAddProvider = addProvider)
        }
        // A finished sign-in leaves the same guarded way as Back: the app stays signed in, so
        // nothing else would take this screen away.
        composable(Routes.ADD_PROVIDER, arguments = listOf(navArgument("provider") { type = NavType.StringType })) {
            val leave = dropUnlessResumed { nav.popBackStack() }
            AddProviderScreen(container, onBack = leave, onSignedIn = leave)
        }
    }
}

private enum class Tab(val route: String, val label: String, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME(Routes.HOME, "Home", Icons.Outlined.Search, Icons.Filled.Search),
    DISCOVER(Routes.DISCOVER, "Discover", Icons.Outlined.Explore, Icons.Filled.Explore),
    LIBRARY(Routes.LIBRARY, "Library", Icons.Outlined.ViewAgenda, Icons.Filled.ViewAgenda),
}

/**
 * Home / Discover / Library with a bottom bar. The scaffold owns insets here: each tab gets a
 * content area already inset for the status bar and the bottom bar, with those insets consumed,
 * so a tab can still add `imePadding()` for its own ask bar.
 */
@Composable
private fun TabShell(
    container: AppContainer,
    onOpenThread: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onAddProvider: (Provider) -> Unit,
) {
    val tabs = rememberNavController()
    LaunchedEffect(tabs) {
        container.sharedQuestion.filterNotNull().collect { if (tabs.currentDestination?.route != Routes.HOME) tabs.openTab(Routes.HOME) }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal),
        bottomBar = { BottomBar(tabs) },
    ) { padding ->
        NavHost(
            navController = tabs,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(padding).consumeWindowInsets(padding),
            enterTransition = { fadeIn(tween(160)) },
            exitTransition = { fadeOut(tween(120)) },
        ) {
            composable(Routes.HOME) {
                HomeScreen(container, onOpenThread = onOpenThread, onOpenSettings = onOpenSettings, onAddProvider = onAddProvider)
            }
            composable(Routes.DISCOVER) { DiscoverScreen(container, onOpenThread = onOpenThread, onOpenSettings = onOpenSettings) }
            composable(Routes.LIBRARY) { LibraryScreen(container, onOpenThread = onOpenThread, onOpenSettings = onOpenSettings) }
        }
    }
}

private fun NavHostController.openTab(route: String) = navigate(route) {
    popUpTo(graph.findStartDestination().id) { saveState = true }
    launchSingleTop = true
    restoreState = true
}

private val BottomBarHeight: Dp = 60.dp

/** Flat bottom bar: hairline top border, icon over a small label, no indicator pill. */
@Composable
private fun BottomBar(tabs: NavHostController) {
    val colors = AppTheme.colors
    val entry by tabs.currentBackStackEntryAsState()
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.background)
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = Dp.Hairline, color = colors.border)
        Row(Modifier.fillMaxWidth().height(BottomBarHeight), horizontalArrangement = Arrangement.SpaceEvenly) {
            Tab.entries.forEach { tab ->
                val selected = entry?.destination?.hierarchy?.any { it.route == tab.route } == true
                BottomBarItem(
                    tab = tab,
                    selected = selected,
                    onClick = {
                        if (selected) return@BottomBarItem
                        tabs.openTab(tab.route)
                    },
                )
            }
        }
    }
}

@Composable
private fun RowScope.BottomBarItem(tab: Tab, selected: Boolean, onClick: () -> Unit) {
    val colors = AppTheme.colors
    val tint = if (selected) colors.textPrimary else colors.textSubtle
    Column(
        Modifier
            .weight(1f)
            .fillMaxHeight()
            .semantics { this.selected = selected }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(if (selected) tab.selectedIcon else tab.icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp))
        Spacer(Modifier.height(3.dp))
        Text(tab.label, style = MaterialTheme.typography.labelSmall, color = tint)
    }
}
