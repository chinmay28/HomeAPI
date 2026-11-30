package io.github.chinmay28.homeapi.phone

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import io.github.chinmay28.homeapi.BuildConfig
import io.github.chinmay28.homeapi.ConfigStore
import io.github.chinmay28.homeapi.DevBadge
import io.github.chinmay28.homeapi.ModeShortcuts
import io.github.chinmay28.homeapi.R
import io.github.chinmay28.homeapi.SettingsActivity
import io.github.chinmay28.homeapi.core.AppMode
import io.github.chinmay28.homeapi.core.ModeSwitch
import android.net.Uri as AndroidUri

/**
 * Run on this phone: HomeAPI as a native app — the web GUI's screens
 * (Dashboard, Entries, Entry Detail, Settings), its tab bar and its + button,
 * over the phone's own database. No server runs and no web view opens.
 *
 * The app bar always says which HomeAPI this is ("On this phone"), and its
 * menu has the one-tap switch to the server.
 */
class NativeActivity : ComponentActivity() {
    private lateinit var model: PhoneModel

    /** "Use server pi.local:9999", kept current: the address can change in settings. */
    private var modeAction by mutableStateOf("")

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (ConfigStore(this).load().mode != AppMode.ON_PHONE) {
            startActivity(ModeShortcuts.open(this, ConfigStore(this).load()))
            finish()
            return
        }
        model = PhoneModel(this)
        setContent {
            HomeApiTheme(model.theme) {
                NativeApp(
                    model = model,
                    modeAction = modeAction,
                    switchMode = { ModeShortcuts.switchTo(this, AppMode.REMOTE) },
                    appSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                    devBadge = { DevBadge.flash(this) },
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Back from settings having switched to the server: that mode's screen takes over.
        val c = ConfigStore(this).load()
        if (::model.isInitialized && c.mode != AppMode.ON_PHONE) {
            startActivity(ModeShortcuts.open(this, c))
            finish()
            return
        }
        modeAction = ModeSwitch.action(c)
    }
}

private object Routes {
    const val DASHBOARD = "dashboard"
    const val ENTRIES = "entries?category={category}&new={new}"
    const val ENTRY = "entry/{id}"
    const val SETTINGS = "settings"

    fun entries(category: String = "", new: Boolean = false) = "entries?category=${AndroidUri.encode(category)}&new=$new"
    fun entry(id: Long) = "entry/$id"
}

private data class Tab(val route: String, val label: String, val icon: ImageVector, val go: String)

private val tabs = listOf(
    Tab(Routes.DASHBOARD, "Dashboard", Icons.Filled.Home, Routes.DASHBOARD),
    Tab(Routes.ENTRIES, "Entries", Icons.AutoMirrored.Filled.List, Routes.entries()),
    Tab(Routes.SETTINGS, "Settings", Icons.Filled.Settings, Routes.SETTINGS),
)

@Composable
private fun NativeApp(model: PhoneModel, modeAction: String, switchMode: () -> Unit, appSettings: () -> Unit, devBadge: () -> Unit) {
    val t = Tokens.current
    val nav = rememberNavController()
    val current by nav.currentBackStackEntryAsState()
    val route = current?.destination?.route
    val formOpen = route == Routes.ENTRIES && current?.arguments?.getBoolean("new") == true
    // As in the web GUI: no + on Settings, and none once the form it opens is up.
    val showFab = !formOpen && route != Routes.SETTINGS

    Scaffold(
        containerColor = t.bg,
        topBar = { Header(modeAction, switchMode, appSettings, devBadge) },
        bottomBar = {
            NavigationBar(containerColor = t.surface, tonalElevation = 0.dp) {
                for (tab in tabs) {
                    val selected = route == tab.route || (tab.route == Routes.ENTRIES && route == Routes.ENTRY)
                    NavigationBarItem(
                        selected = selected,
                        onClick = { go(nav, tab.go) },
                        icon = { Icon(tab.icon, contentDescription = null) },
                        label = { Text(tab.label, fontSize = 12.sp) },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = t.accent, selectedTextColor = t.accent,
                            unselectedIconColor = t.muted, unselectedTextColor = t.muted,
                            indicatorColor = t.primary.copy(alpha = 0.18f),
                        ),
                    )
                }
            }
        },
        floatingActionButton = {
            if (showFab) {
                FloatingActionButton(onClick = { go(nav, Routes.entries(new = true)) }, containerColor = t.primary, contentColor = t.primaryInk, shape = CircleShape) {
                    Icon(Icons.Filled.Add, contentDescription = "New entry")
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = Routes.DASHBOARD, modifier = Modifier.padding(padding).imePadding()) {
            composable(Routes.DASHBOARD) {
                Page {
                    DashboardScreen(
                        model,
                        openEntry = { nav.navigate(Routes.entry(it)) },
                        openCategory = { go(nav, Routes.entries(category = it)) },
                        newEntry = { go(nav, Routes.entries(new = true)) },
                    )
                }
            }
            composable(
                Routes.ENTRIES,
                arguments = listOf(
                    navArgument("category") { type = NavType.StringType; defaultValue = "" },
                    navArgument("new") { type = NavType.BoolType; defaultValue = false },
                ),
            ) { entry ->
                Page {
                    EntriesScreen(
                        model,
                        initialCategory = entry.arguments?.getString("category").orEmpty(),
                        formOpen = entry.arguments?.getBoolean("new") == true,
                        setFormOpen = { open -> go(nav, Routes.entries(category = entry.arguments?.getString("category").orEmpty(), new = open)) },
                        openEntry = { nav.navigate(Routes.entry(it)) },
                    )
                }
            }
            composable(Routes.ENTRY, arguments = listOf(navArgument("id") { type = NavType.LongType })) { entry ->
                Page { EntryDetailScreen(model, entry.arguments?.getLong("id") ?: 0) { nav.popBackStack() } }
            }
            composable(Routes.SETTINGS) {
                Page { SettingsScreen(model, modeAction, switchMode, appSettings, devBadge) }
            }
        }
    }
}

/** A tab's destination replaces the one before it, as the web GUI's links do. */
private fun go(nav: NavHostController, route: String) {
    if (route == Routes.DASHBOARD) {
        nav.popBackStack(Routes.DASHBOARD, inclusive = false)
        return
    }
    nav.navigate(route) { popUpTo(Routes.DASHBOARD) }
}

/** `main`: the one scrolling box, padded like the web GUI's page. */
@Composable
private fun Page(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 16.dp)) {
        content()
        Spacer(Modifier.height(72.dp)) // room above the + button
    }
}

/**
 * `.app__header`: the logo and "HomeAPI" over the version, which HomeAPI
 * this is, the menu with the mode switch, and the developer badge.
 */
@Composable
private fun Header(modeAction: String, switchMode: () -> Unit, appSettings: () -> Unit, devBadge: () -> Unit) {
    val t = Tokens.current
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.background(t.bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.homeapi_logo), contentDescription = null, modifier = Modifier.size(30.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text("HomeAPI", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = t.text)
                Text(BuildConfig.VERSION_NAME, fontFamily = Mono, fontSize = 10.sp, color = t.muted)
            }
            Spacer(Modifier.width(10.dp))
            // Always in view: which HomeAPI this is.
            Text(
                ModeSwitch.ON_PHONE_LABEL,
                fontFamily = Mono,
                fontSize = 11.sp,
                color = t.accent,
                modifier = Modifier.clip(Radius).background(t.primary.copy(alpha = 0.18f)).clickable { menu = true }.padding(horizontal = 8.dp, vertical = 3.dp),
            )
            Spacer(Modifier.weight(1f))
            Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "Menu", tint = t.muted) }
                DropdownMenu(menu, { menu = false }) {
                    DropdownMenuItem({ Text(modeAction) }, { menu = false; switchMode() })
                    DropdownMenuItem({ Text("App settings") }, { menu = false; appSettings() })
                }
            }
            Box(Modifier.size(44.dp).clip(CircleShape).clickable(onClickLabel = "Show the developer badge") { devBadge() }, contentAlignment = Alignment.Center) {
                Image(painterResource(R.drawable.dev_badge), contentDescription = "Show the developer badge", modifier = Modifier.size(32.dp).clip(CircleShape))
            }
        }
        HorizontalDivider(color = t.border)
    }
}

