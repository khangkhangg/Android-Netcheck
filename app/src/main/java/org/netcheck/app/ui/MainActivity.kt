package org.netcheck.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Text
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import kotlinx.coroutines.launch
import org.netcheck.app.core.Graph
import org.netcheck.app.core.Risk
import org.netcheck.app.core.RiskReason
import org.netcheck.app.engine.Debug
import org.netcheck.app.core.Theme
import org.netcheck.app.ui.screens.AdsScreen
import org.netcheck.app.ui.screens.AlertsScreen
import org.netcheck.app.ui.screens.AppScreen
import org.netcheck.app.ui.screens.BlockedScreen
import org.netcheck.app.ui.screens.BlockingScreen
import org.netcheck.app.ui.screens.CallRulesScreen
import org.netcheck.app.ui.screens.CallsScreen
import org.netcheck.app.ui.screens.ConnectionScreen
import org.netcheck.app.ui.screens.EngineScreen
import org.netcheck.app.ui.screens.HotspotScreen
import org.netcheck.app.ui.screens.ListsScreen
import org.netcheck.app.ui.screens.MainTabs
import org.netcheck.app.ui.screens.RiskyScreen
import org.netcheck.app.ui.screens.ScanScreen
import org.netcheck.app.ui.screens.SettingsScreen
import org.netcheck.app.ui.screens.TailscaleScreen
import org.netcheck.app.ui.screens.VpnScreen
import org.netcheck.app.ui.screens.VpnServiceScreen
import org.netcheck.app.ui.screens.WatchScreen
import org.netcheck.app.ui.screens.WatchedScreen
import org.netcheck.app.ui.screens.counted
import org.netcheck.app.ui.screens.tabRoutes
import org.netcheck.app.ui.theme.Net
import org.netcheck.app.ui.theme.NetcheckTheme

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Graph.settings.state.value.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        enableEdgeToEdge()
        setContent {
            val prefs by Graph.settings.state.collectAsStateWithLifecycle()
            val dark = when (prefs.theme) {
                Theme.SYSTEM -> isSystemInDarkTheme()
                Theme.DARK -> true
                Theme.LIGHT -> false
            }
            // The app theme can differ from the phone's, and the system bar icons must match the app.
            LaunchedEffect(dark) {
                val style = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark }
                enableEdgeToEdge(style, style)
            }
            NetcheckTheme(prefs.theme) {
                val locked by AppLock.locked.collectAsStateWithLifecycle()
                // Without a screen lock on the phone, Android could never unlock this.
                val hide = prefs.appLock && locked && AppLock.available(this)
                LaunchedEffect(prefs.appLock) {
                    // Also hides the screens from the list of recent apps.
                    if (prefs.appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
                // Keeps the open page and the file that the user picks while the lock shows.
                val holder = rememberSaveableStateHolder()
                if (hide) LockScreen() else holder.SaveableStateProvider("root") {
                    AskForNotifications()
                    Root()
                }
            }
        }
    }

    override fun onStart() {
        AppLock.onStart()
        super.onStart()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) AppLock.onStop(this)
    }
}

@Composable
private fun AskForNotifications() {
    val context = LocalContext.current
    var asked by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 && !asked && !Graph.settings.state.value.onboarded &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            asked = true
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun Root() {
    val nav = rememberNavController()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var root by rememberSaveable { mutableStateOf(Route.STATUS) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val openMenu: () -> Unit = { scope.launch { drawer.open() } }

    ModalNavigationDrawer(
        drawerState = drawer,
        // Swipes on the main screen change tabs, so they only close the drawer.
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = Net.c.bar) {
                Menu(if (route in tabRoutes) tabRoutes[tab] else route) { target ->
                    scope.launch { drawer.close() }
                    val isTab = target in tabRoutes
                    nav.navigate(target) {
                        popUpTo(root) { inclusive = isTab }
                        launchSingleTop = !isTab
                    }
                    if (isTab) root = target
                }
            }
        },
    ) {
        Box(
            Modifier.fillMaxSize().background(Net.c.bg)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom)),
        ) { Screens(nav, openMenu) { tab = it } }
        // Added while the drawer is open, so that it runs before the back handler of NavHost.
        if (drawer.isOpen) BackHandler { scope.launch { drawer.close() } }
    }
}

@Composable
private fun Screens(nav: NavHostController, onMenu: () -> Unit, onTab: (Int) -> Unit) {
    NavHost(nav, startDestination = Route.STATUS) {
        tabRoutes.forEachIndexed { i, route -> composable(route) { MainTabs(nav, onMenu, i, onTab) } }
        composable("${Route.CONNECTION}/{id}", listOf(navArgument("id") { type = NavType.LongType })) {
            ConnectionScreen(nav, it.arguments!!.getLong("id"))
        }
        composable("${Route.APP}/{pkg}") { AppScreen(nav, it.arguments!!.getString("pkg")!!) }
        composable(Route.WATCH) { WatchScreen(nav) }
        composable("${Route.WATCH}/{pkg}") { WatchedScreen(nav, it.arguments!!.getString("pkg")!!) }
        composable(Route.ALERTS) { AlertsScreen(nav, onMenu) }
        composable(Route.RISKY) { RiskyScreen(nav, onMenu) }
        composable(Route.SCAN) { ScanScreen(nav, onMenu) }
        composable(Route.CALLS) { CallsScreen(nav, onMenu) }
        composable(Route.CALL_RULES) { CallRulesScreen(nav, onMenu) }
        composable(Route.BLOCKING) { BlockingScreen(nav, onMenu) }
        composable(Route.ADS) { AdsScreen(nav) }
        composable(Route.BLOCKED) { BlockedScreen(nav) }
        composable(Route.ENGINE) { EngineScreen(nav) }
        composable(Route.SETTINGS) { SettingsScreen(nav, onMenu) }
        composable(Route.LISTS) { ListsScreen(nav, onMenu) }
        composable(Route.VPN) { VpnScreen(nav) }
        composable("${Route.VPN_SERVICE}/{id}") { VpnServiceScreen(nav, it.arguments!!.getString("id")!!) }
        composable(Route.TAILSCALE) { TailscaleScreen(nav) }
        composable(Route.HOTSPOT) { HotspotScreen(nav) }
    }
}

@Composable
private fun Menu(current: String?, onOpen: (String) -> Unit) {
    val running by Graph.engine.running.collectAsStateWithLifecycle()
    val prefs by Graph.settings.state.collectAsStateWithLifecycle()
    val alerts by Graph.store.alerts.collectAsStateWithLifecycle(emptyList())
    val apps by Graph.store.apps.collectAsStateWithLifecycle(emptyList())
    val report by Graph.scanner.report.collectAsStateWithLifecycle()
    val watched by Graph.store.watched.collectAsStateWithLifecycle(emptyList())

    Column(Modifier.verticalScroll(rememberScrollState())) {
        Column(Modifier.padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 16.dp)) {
            Text("Netcheck", color = Net.c.text, style = Net.title)
            val debug by Debug.session.collectAsStateWithLifecycle()
        val watched = debug?.name ?: if (prefs.watchOnly.isEmpty()) "all apps" else counted(prefs.watchOnly.size, "app", "apps")
            Text(if (running) "Watching $watched" else "Stopped", color = if (running) Net.c.ok else Net.c.mute, style = Net.small)
        }
        HorizontalDivider(Modifier.padding(bottom = 8.dp), color = Net.c.line)
        val item = @Composable { route: String, label: String, icon: ImageVector, count: Int ->
            MenuItem(label, icon, count, route == current) { onOpen(route) }
        }
        item(Route.STATUS, "Status", Icons.Home, 0)
        item(Route.ALERTS, "Alerts", Icons.Alert, alerts.size)
        item(Route.RISKY, "High risk apps", Icons.Trash, apps.count { it.risk == Risk.HIGH && !it.kept })
        item(Route.WATCH, "Watch list", Icons.Eye, watched.count { it.unusual.isNotEmpty() })
        val spyware = report?.checks.orEmpty().filter { it.kind == RiskReason.Kind.SPYWARE }.sumOf { it.matches.size }
        item(Route.SCAN, "Spyware scan", Icons.Search, spyware)
        item(Route.CALLS, "Calls", Icons.Phone, 0)
        item(Route.BLOCKING, "Blocking", Icons.Shield, 0)
        item(Route.CONNECTIONS, "Connections", Icons.List, 0)
        item(Route.APPS, "Apps", Icons.Grid, 0)
        item(Route.COUNTRIES, "Countries", Icons.Globe, 0)
        item(Route.LISTS, "Public lists", Icons.Save, 0)
        item(Route.SETTINGS, "Settings", Icons.Tune, 0)
        Text("Free and open source. Records stay on this phone.", Modifier.padding(24.dp), Net.c.mute, style = Net.tiny)
    }
}

@Composable
private fun MenuItem(label: String, icon: ImageVector, count: Int, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(if (selected) Net.c.tile else Net.c.bar)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = Net.c.text)
        Text(label, Modifier.weight(1f), Net.c.text, style = Net.body)
        if (count > 0) Text("$count", color = Net.c.high, style = Net.label)
    }
}
