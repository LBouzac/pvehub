@file:OptIn(ExperimentalLayoutApi::class)

package com.lbouzac.pvehub

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

// Portage de ios/Sources/PVEHub/App.swift

class MainActivity : ComponentActivity() {
    val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { Push.answered(this, it) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Theme { Root() } }
        if (savedInstanceState == null) follow(intent)
        if (Hub.ov == null) Hub.go { Hub.start() }
        // rafraîchissement toutes les 5 s, en pause quand l'app est en arrière-plan ; maintenance toutes les 5 min, version toutes les heures
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                snapshotFlow { Hub.loggedIn }.collectLatest { logged ->
                    if (logged) coroutineScope {
                        openLink()
                        Push.auto(this@MainActivity)
                        launch { while (true) { Hub.refresh(); delay(5_000) } }
                        launch {
                            var n = 0
                            while (true) {
                                delay(300_000)
                                Hub.loadMaint()
                                if (++n % 12 == 0) Hub.checkVersion()
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        follow(intent)
    }

    // en arrière-plan, le serveur continue la réponse de l'assistant et notifie ; on s'y raccroche au retour
    override fun onStart() { super.onStart(); Hub.chat.resumeRuns() }
    override fun onStop() { Hub.chat.stopFollowing(); super.onStop() }

    /** Notification touchée : même lien que la version web, « /#maint », « /#g=lxc/101 »… Il attend la connexion si l'app vient d'être relancée. */
    private var link: String? = null
    private fun follow(i: Intent) {
        if (i.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return // rouverte depuis les apps récentes : lien déjà suivi
        link = i.getStringExtra("url")
        if (Hub.loggedIn) openLink()
    }
    private fun openLink() {
        link?.let { Hub.openLink(it.trimStart('/', '#')) }
        link = null
    }
}

// ---- Apparence
var mode by Pref("mode", "auto")
var accent by Pref("accent", "blue")
val ACCENTS = listOf(
    "blue" to "Bleu", "indigo" to "Indigo", "purple" to "Violet", "pink" to "Rose", "red" to "Rouge",
    "orange" to "Orange", "green" to "Vert", "teal" to "Turquoise", "mono" to "Noir et blanc",
)
fun accentTint(k: String, dark: Boolean): Color = when (k) {
    "indigo" -> if (dark) Color(0xFF7D7AFF) else Indigo
    "purple" -> Purple
    "pink" -> Pink
    "red" -> Red
    "orange" -> Orange
    "green" -> Green
    "teal" -> Teal
    "mono" -> if (dark) Color.White else Color.Black
    else -> if (dark) Color(0xFF3D9BFF) else Blue
}

@Composable
fun Theme(content: @Composable () -> Unit) {
    val dark = when (mode) { "light" -> false; "dark" -> true; else -> isSystemInDarkTheme() }
    val tint = accentTint(accent, dark)
    val onTint = if (tint.luminance() > 0.5f) Color.Black else Color.White
    val text = if (dark) Color.White else Color.Black
    val grey = if (dark) Color(0xFFA1A1A8) else Color(0xFF65656B)
    val back = if (dark) Color.Black else Color(0xFFF2F2F7)
    val card = if (dark) Color(0xFF1C1C1E) else Color.White
    val fill = if (dark) Color(0xFF38383B) else Color(0xFFE3E3E8)
    val activity = androidx.activity.compose.LocalActivity.current as? ComponentActivity
    LaunchedEffect(dark) {
        val bar = if (dark) SystemBarStyle.dark(Color.Transparent.toArgb()) else SystemBarStyle.light(Color.Transparent.toArgb(), Color(0x66000000).toArgb())
        activity?.enableEdgeToEdge(bar, bar)
    }
    val base = if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(
        base.copy(
            primary = tint, onPrimary = onTint, primaryContainer = tint, onPrimaryContainer = onTint,
            secondaryContainer = tint.copy(alpha = 0.2f), onSecondaryContainer = text, surfaceTint = tint,
            background = back, onBackground = text, surface = card, onSurface = text, surfaceVariant = fill, onSurfaceVariant = grey,
            surfaceContainerLowest = card, surfaceContainerLow = card, surfaceContainer = card,
            surfaceContainerHigh = if (dark) Color(0xFF2C2C2E) else Color.White, surfaceContainerHighest = fill,
            outline = grey, outlineVariant = if (dark) Color(0xFF38383B) else Color(0xFFDCDCE0), error = Red,
        ),
        content = content,
    )
}

@Composable
fun Root() {
    val focus = LocalFocusManager.current
    // toucher hors d'un champ baisse le clavier
    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).pointerInput(Unit) { detectTapGestures { focus.clearFocus() } }) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
            when {
                Hub.loggedIn -> MainTabs()
                Hub.starting -> CircularProgressIndicator(Modifier.align(Alignment.Center))
                else -> LoginView()
            }
        }
        ToastHost()
    }
    DialogHost()
}

private val TABS = listOf(
    Triple(Tab.Server, "Serveur", Icons.Default.Dns), Triple(Tab.Guests, "Machines", Icons.Default.Inventory2),
    Triple(Tab.Apps, "Apps", Icons.Default.Apps), Triple(Tab.Exec, "Commandes", Icons.Default.Terminal),
    Triple(Tab.Chat, "Assistant", Icons.Default.ChatBubble),
)

@Composable
fun MainTabs() {
    // défilement et recherche gardés en changeant d'onglet ou en remontant d'un écran ; un écran refermé les oublie
    val saved = rememberSaveableStateHolder()
    val seen = remember { mutableSetOf<String>() }
    val keys = listOf("${Hub.tab}/") + Hub.path.mapIndexed { i, r -> "${Hub.tab}/$i/$r" }
    LaunchedEffect(keys) {
        seen.filter { it.startsWith(keys[0]) && it !in keys }.forEach { saved.removeState(it); seen -= it }
        seen += keys
    }
    Column(Modifier.fillMaxSize().imePadding()) {
        Box(
            Modifier.weight(1f).consumeWindowInsets(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            val route = Hub.path.lastOrNull()
            saved.SaveableStateProvider(keys.last()) {
                when (route) {
                    is Route.Guest -> GuestDetail(route.id)
                    Route.Maint -> MaintView()
                    is Route.Journal -> JournalView(route.filter)
                    Route.Sched -> SchedView()
                    Route.Store -> StoreView()
                    Route.Chats -> ChatsView()
                    null -> when (Hub.tab) {
                        Tab.Server -> ServerView()
                        Tab.Guests -> GuestsView()
                        Tab.Apps -> AppsView()
                        Tab.Exec -> ExecView()
                        Tab.Chat -> ChatView()
                    }
                }
            }
        }
        if (WindowInsets.isImeVisible) Spacer(Modifier.navigationBarsPadding()) // clavier plus bas que la barre système (flottant, physique)
        else NavigationBar {
            TABS.filter { it.first != Tab.Chat || Hub.hermes }.forEach { (t, label, icon) ->
                NavigationBarItem(
                    selected = Hub.tab == t,
                    onClick = { if (Hub.tab == t) Hub.path.clear() else Hub.tab = t }, // retoucher l'onglet ramène à son premier écran
                    icon = { Icon(icon, null) },
                    label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                )
            }
        }
    }
    BackHandler(Hub.path.isNotEmpty() || Hub.tab != Tab.Server) { if (Hub.path.isNotEmpty()) Hub.pop() else Hub.tab = Tab.Server }
    if (Hub.showSettings) SettingsView()
    Hub.textSheet?.let { TextSheetView(it) }
}

/** Boutons communs à droite de la barre : « en direct » et réglages */
@Composable
fun HubButtons(live: Boolean) {
    if (live) Row(Modifier.padding(end = 4.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        Dot(if (Hub.online) Green else Red)
        Sub(if (Hub.online) "en direct" else "hors ligne")
    }
    IconButton({ Hub.showSettings = true }) {
        BadgedBox({ if (Hub.ver?.get("available")?.bool == true) Badge(containerColor = Red) }) { Icon(Icons.Default.Settings, "Réglages") }
    }
}

@Composable
fun LoginView() {
    var server by remember { mutableStateOf(API.server) }
    var password by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    suspend fun login() {
        busy = true
        error = ""
        server = withScheme(server.trim()).trimEnd('/')
        if (server != API.server) Push.forget() // l'ancien serveur n'alerte plus ce téléphone
        API.server = server
        Session.set(null) // le cookie d'un autre serveur ne part jamais vers celui-ci
        try {
            API.post("/api/login", mapOf("password" to password))
            password = ""
            Hub.ov = API.get("/api/overview")
            Hub.online = true
            Hub.loggedIn = true
            Hub.go { Hub.afterLogin() }
        } catch (e: APIError) {
            error = e.message.orEmpty()
        } finally {
            busy = false
        }
    }

    Screen("") {
        item {
            Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                Icon(Icons.Default.Dns, null, Modifier.size(56.dp), tint = accentColor)
                Text("PVE Hub", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            }
        }
        item {
            Group("Ton serveur PVE Hub") {
                Line {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) {
                        InputField(server, { server = it }, "Adresse", hint = "http://192.168.1.20:8080", keyboard = KeyboardType.Uri)
                        InputField(password, { password = it }, "Mot de passe", secure = true)
                    }
                }
            }
            if (error.isEmpty()) Footer("L'adresse affichée à la fin de l'installation, ou ton adresse Tailscale en https.")
            else Footer(error, Red)
        }
        item {
            Button({ Hub.go { login() } }, Modifier.fillMaxWidth(), enabled = !busy && server.isNotBlank()) {
                Text(if (busy) "Connexion…" else "Se connecter", fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
        }
    }
}
