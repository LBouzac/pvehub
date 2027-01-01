@file:OptIn(ExperimentalMaterial3Api::class)

package com.lbouzac.pvehub

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.SSLException
import kotlin.reflect.KProperty
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException

// Portage de ios/Sources/PVEHub/Core.swift

lateinit var app: Context
    private set
lateinit var prefs: SharedPreferences
    private set

class PVEHubApp : Application() {
    override fun onCreate() {
        super.onCreate()
        app = this
        prefs = getSharedPreferences("pvehub", MODE_PRIVATE)
    }
}

/** Réglage gardé sur l'appareil et suivi par l'interface (l'équivalent d'@AppStorage) */
class Pref(private val key: String, default: String) {
    private var state by mutableStateOf(prefs.getString(key, null) ?: default)
    operator fun getValue(t: Any?, p: KProperty<*>): String = state
    operator fun setValue(t: Any?, p: KProperty<*>, v: String) {
        state = v
        prefs.edit().putString(key, v).apply()
    }
}

// ---- Session (cookie chiffré par une clé du Keystore)
object Session {
    private const val ALIAS = "pvehub-session"
    private const val AES = "AES/GCM/NoPadding"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(
                KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build()
            )
            generateKey()
        }
    }

    /** null si absent ou illisible (clé perdue) : il suffit alors de se reconnecter */
    @Synchronized
    fun get(): String? = try {
        prefs.getString("session", null)?.let { s ->
            val b = Base64.decode(s, Base64.NO_WRAP)
            val c = Cipher.getInstance(AES).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, b, 0, 12)) }
            String(c.doFinal(b, 12, b.size - 12))
        }
    } catch (_: Exception) {
        null
    }

    @Synchronized
    fun set(v: String?) {
        if (v.isNullOrEmpty()) return prefs.edit().remove("session").apply()
        val c = Cipher.getInstance(AES).apply { init(Cipher.ENCRYPT_MODE, key()) }
        prefs.edit().putString("session", Base64.encodeToString(c.iv + c.doFinal(v.toByteArray()), Base64.NO_WRAP)).apply()
    }
}

// ---- API
open class APIError(message: String) : Exception(message)
class Unauthorized : APIError("Non connecté")
/** Pas de réponse du serveur (les messages d'Android sont en anglais et techniques) */
class NetworkError(e: IOException) : APIError(
    when (e) {
        is UnknownHostException -> "Serveur introuvable : vérifie l'adresse et ta connexion"
        is SocketTimeoutException -> "Le serveur ne répond pas"
        is ConnectException -> "Connexion au serveur impossible"
        is SSLException -> "Connexion sécurisée (https) impossible"
        else -> "Connexion au serveur interrompue"
    }
)

object API {
    var onUnauthorized: () -> Unit = {}
    var server: String
        get() = prefs.getString("server", "") ?: ""
        set(v) = prefs.edit().putString("server", v).apply()

    // le Journal et la liste des appareils lisent l'appareil dans le User-Agent ; un en-tête n'accepte que l'ASCII
    private val userAgent = "PVEHub-Android (${Build.MODEL}; Android ${Build.VERSION.RELEASE})".filter { it in ' '..'~' }

    private fun open(path: String, q: Map<String, String>): HttpURLConnection {
        val u = runCatching { URI(server) }.getOrNull()
        if (u?.host == null || u.scheme?.lowercase() !in listOf("http", "https")) throw APIError("Adresse du serveur invalide")
        val query = q.toSortedMap().entries.joinToString("&") { URLEncoder.encode(it.key, "UTF-8") + "=" + URLEncoder.encode(it.value, "UTF-8") }
        return (URL(server + path + if (query.isEmpty()) "" else "?$query").openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 90_000 // une commande peut durer 60 s
            useCaches = false
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("User-Agent", userAgent)
            Session.get()?.let { setRequestProperty("Cookie", "pvehub=$it") }
        }
    }

    /** Ouvre la connexion hors du fil principal ; l'annulation la coupe aussitôt, même pendant une lecture. */
    private suspend fun <T> connect(path: String, q: Map<String, String>, block: suspend CoroutineScope.(HttpURLConnection) -> T): T =
        withContext(Dispatchers.IO) {
            val c = open(path, q)
            val guard = launch { try { awaitCancellation() } finally { c.disconnect() } }
            try {
                block(c)
            } catch (e: IOException) {
                ensureActive() // coupée par l'annulation : pas une panne de réseau
                throw NetworkError(e)
            } finally {
                guard.cancelAndJoin()
            }
        }

    private suspend fun request(path: String, q: Map<String, String>, body: Map<String, Any?>?): J {
        val (code, j, status) = connect(path, q) { c ->
            if (body != null) {
                val data = jsonOf(body).toString().toByteArray()
                c.requestMethod = "POST"
                // le serveur répond à /api/logout et aux 401 sans lire le corps : la requête suivante de la même connexion serait illisible
                c.setRequestProperty("Connection", "close")
                c.doOutput = true
                c.setFixedLengthStreamingMode(data.size) // sans quoi Android peut rejouer seul une requête coupée
                c.outputStream.use { it.write(data) }
            }
            val code = c.responseCode
            val text = (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            if (code in 200..299) {
                // connexion, ou première session après « Définir un mot de passe »
                c.headerFields.entries.filter { it.key.equals("Set-Cookie", ignoreCase = true) }.flatMap { it.value }
                    .firstOrNull { it.startsWith("pvehub=") }?.let { Session.set(it.substringAfter("=").substringBefore(";")) }
            }
            Triple(code, try { J.parse(text) } catch (_: JSONException) { null }, c.responseMessage)
        }
        if (code == 401) {
            onUnauthorized()
            throw Unauthorized()
        }
        if (code !in 200..299) throw APIError(j?.get("error")?.str.orEmpty().ifEmpty { "Erreur $code ${status.orEmpty()}".trim() })
        return j ?: throw APIError("Réponse inattendue : cette adresse n'est pas celle de PVE Hub")
    }

    suspend fun get(path: String, q: Map<String, String> = emptyMap()): J = request(path, q, null)
    suspend fun post(path: String, body: Map<String, Any?> = emptyMap()): J = request(path, emptyMap(), body)

    /** Flux SSE : [onData] reçoit, sur le fil principal, chaque ligne « data: » ; renvoie le code HTTP. */
    suspend fun stream(path: String, q: Map<String, String>, onData: suspend (String) -> Unit): Int {
        val code = connect(path, q) { c ->
            c.responseCode.also { code ->
                if (code in 200..299) c.inputStream.bufferedReader().use { r ->
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.startsWith("data:")) withContext(Dispatchers.Main) { onData(line.substring(5).trim()) }
                    }
                }
            }
        }
        if (code == 401) onUnauthorized()
        return code
    }
}

/** Comme runCatching, sans avaler l'annulation d'une coroutine */
suspend fun <T> tryGet(block: suspend () -> T): T? = try { block() } catch (_: APIError) { null }

/** Tâche de fond d'un écran : en pause quand l'app n'est plus visible, relancée au retour */
@Composable
fun WhileVisible(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val life = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(*keys) { life.repeatOnLifecycle(Lifecycle.State.STARTED, block) }
}

// ---- Boîtes de dialogue
object Dialog {
    data class Field(
        val placeholder: String, val value: String = "", val secure: Boolean = false, val keyboard: KeyboardType = KeyboardType.Text,
    )
    class Request(
        val title: String?, val message: String?, val buttons: List<Pair<String, Boolean>>, val fields: List<Field>,
        val done: CompletableDeferred<Pair<Int, List<String>>> = CompletableDeferred(),
    )

    val queue = mutableStateListOf<Request>()

    private suspend fun ask(r: Request): Pair<Int, List<String>> {
        queue += r
        try { return r.done.await() } finally { queue -= r }
    }

    /** Feuille d'actions : index du bouton choisi, ou -1. Un bouton : (texte, destructeur). */
    suspend fun actions(title: String?, message: String?, buttons: List<Pair<String, Boolean>>): Int =
        ask(Request(title, message, buttons, emptyList())).first

    suspend fun confirm(title: String, message: String? = null, label: String = "Confirmer", danger: Boolean = false): Boolean =
        actions(title, message, listOf(label to danger)) == 0

    /** Petit formulaire : les valeurs saisies, ou null si annulé. */
    suspend fun form(title: String, message: String?, fields: List<Field>, ok: String = "OK"): List<String>? =
        ask(Request(title, message, listOf(ok to false), fields)).let { (i, v) -> v.takeIf { i == 0 } }
}

@Composable
fun DialogHost() {
    val r = Dialog.queue.firstOrNull() ?: return
    key(r) {
        val values = remember { r.fields.map { it.value }.toMutableStateList() }
        fun answer(i: Int) { r.done.complete(i to values.toList()) }
        val single = r.buttons.singleOrNull()
        AlertDialog(
            onDismissRequest = { answer(-1) },
            title = r.title?.let { { Text(it) } },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    r.message?.let { Text(it) }
                    r.fields.forEachIndexed { i, f ->
                        InputField(values[i], { values[i] = it }, f.placeholder, secure = f.secure, keyboard = f.keyboard)
                    }
                    if (single == null) r.buttons.forEachIndexed { i, (label, danger) ->
                        TextButton({ answer(i) }, Modifier.fillMaxWidth()) {
                            Text(label, Modifier.fillMaxWidth(), color = if (danger) Red else Color.Unspecified)
                        }
                    }
                }
            },
            confirmButton = {
                if (single != null) TextButton({ answer(0) }) { Text(single.first, color = if (single.second) Red else Color.Unspecified) }
                else TextButton({ answer(-1) }) { Text("Annuler") }
            },
            dismissButton = if (single != null) ({ TextButton({ answer(-1) }) { Text("Annuler") } }) else null,
        )
    }
}

// ---- Toasts
data class Toast(val id: Long, val text: String)

/** À poser dans chaque fenêtre (écran principal et feuilles) : une feuille recouvre celle du dessous */
@Composable
fun BoxScope.ToastHost() {
    Column(
        Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(start = 20.dp, end = 20.dp, bottom = 96.dp).animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp), horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Hub.toasts.forEach { t ->
            key(t.id) {
                Surface(
                    shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.inverseSurface, shadowElevation = 6.dp,
                ) {
                    Text(
                        t.text, Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

fun copyText(t: String) {
    app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("PVE Hub", t))
    Hub.toast("📋 Copié")
}

// ---- Couleurs (celles d'iOS)
val Blue = Color(0xFF007AFF)
val Indigo = Color(0xFF5856D6)
val Purple = Color(0xFFAF52DE)
val Pink = Color(0xFFFF2D55)
val Red = Color(0xFFFF3B30)
val Orange = Color(0xFFFF9500)
val Green = Color(0xFF34C759)
val Teal = Color(0xFF30B0C7)
val Gray = Color(0xFF8E8E93)
val accentColor: Color @Composable get() = MaterialTheme.colorScheme.primary
val secondary: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
val fill: Color @Composable get() = MaterialTheme.colorScheme.surfaceVariant

// ---- Petits composants
@Composable
fun IconBox(icon: ImageVector, color: Color, size: Dp = 30.dp) {
    Box(Modifier.size(size).background(color, RoundedCornerShape(size * 0.24f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.62f), tint = if (color.luminance() > 0.7f) Color.Black else Color.White)
    }
}

@Composable
fun UsageBar(value: Double) {
    val v = (if (value.isFinite()) value else 0.0).coerceIn(0.0, 100.0)
    LinearProgressIndicator(
        progress = { (v / 100).toFloat() }, modifier = Modifier.fillMaxWidth().height(4.dp),
        color = if (v > 90) Red else if (v > 75) Orange else accentColor, trackColor = fill, gapSize = 0.dp, drawStopIndicator = {},
    )
}

@Composable
fun Dot(color: Color) = Box(Modifier.size(9.dp).background(color, CircleShape))

@Composable
fun StatusDot(status: String) = Dot(
    when (status) {
        "running", "online" -> Green
        "paused" -> Orange
        else -> secondary.copy(alpha = 0.5f)
    }
)

/** Ligne « titre … valeur » avec une barre de progression dessous */
@Composable
fun MeterRow(title: String, detail: String, value: Double, icon: ImageVector? = null, color: Color = accentColor) = Line {
    icon?.let { IconBox(it, color) }
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Sub(detail)
        }
        UsageBar(value)
    }
}

@Composable
fun Pill(text: String, color: Color = fill, fg: Color = secondary) = Text(
    text, Modifier.background(color, CircleShape).padding(horizontal = 8.dp, vertical = 2.dp),
    color = fg, style = MaterialTheme.typography.labelMedium, maxLines = 1,
)

@Composable
fun Sub(text: String, color: Color = secondary, maxLines: Int = Int.MAX_VALUE) =
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

@Composable
fun LoadingRow(text: String = "Chargement…") = Line { Text(text, color = secondary) }

@Composable
fun SectionHeader(text: String) = Text(
    text, Modifier.semantics { heading() }, color = secondary, style = MaterialTheme.typography.titleSmall,
)

// ---- Listes façon iOS
/** Section : titre, carte de lignes [Line] séparées par un filet, note dessous */
@Composable
fun Group(title: String? = null, footer: String? = null, action: Pair<String, () -> Unit>? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        if (title != null || action != null) Row(
            Modifier.fillMaxWidth().heightIn(min = 32.dp).padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) { SectionHeader(title.orEmpty()) }
            action?.let { (label, run) -> TextButton(run) { Text(label) } }
        }
        // le fond de la colonne apparaît entre les lignes : c'est le filet
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.outlineVariant),
            verticalArrangement = Arrangement.spacedBy(1.dp), content = content,
        )
        if (!footer.isNullOrEmpty()) Footer(footer)
    }
}

@Composable
fun Footer(text: String, color: Color = secondary) =
    Text(text, Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = color, style = MaterialTheme.typography.bodySmall)

@Composable
fun Line(
    onClick: (() -> Unit)? = null, modifier: Modifier = Modifier, enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) = Row(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)
        .then(if (onClick != null) Modifier.clickable(enabled = enabled, onClick = onClick) else Modifier)
        .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 10.dp).then(modifier),
    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically, content = content,
)

/** Icône, titre et sous-titre ; [end] à droite */
@Composable
fun LinkRow(
    icon: ImageVector, color: Color, title: String, subtitle: String = "", subColor: Color = secondary, chevron: Boolean = false,
    onClick: (() -> Unit)? = null, end: @Composable RowScope.() -> Unit = {},
) = Line(onClick) {
    IconBox(icon, color)
    Column(Modifier.weight(1f)) {
        Text(title)
        if (subtitle.isNotEmpty()) Sub(subtitle, subColor)
    }
    end()
    if (chevron) Chevron()
}

@Composable
fun Chevron() = Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = secondary.copy(alpha = 0.6f))

@Composable
fun InfoLine(label: String, value: String, color: Color = secondary) = Line {
    Text(label)
    Text(value, Modifier.weight(1f), color = color, textAlign = TextAlign.End)
}

@Composable
fun ButtonLine(text: String, color: Color = accentColor, enabled: Boolean = true, main: Boolean = false, onClick: () -> Unit) =
    Line(onClick, enabled = enabled) {
        Text(
            text, Modifier.weight(1f).alpha(if (enabled) 1f else 0.4f), color = color,
            fontWeight = if (main) FontWeight.Bold else null, textAlign = if (main) TextAlign.Center else null,
        )
    }

@Composable
fun SwitchLine(on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit, content: @Composable RowScope.() -> Unit) =
    Line({ onChange(!on) }, Modifier.semantics { role = Role.Switch; toggleableState = ToggleableState(on) }, enabled) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Alignment.CenterVertically, content = content)
        Switch(on, null, enabled = enabled)
    }

/** Choix dans un menu déroulant ; options : (valeur, texte) */
@Composable
fun PickLine(label: String, options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Line({ open = true }) {
        Text(label)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    options.firstOrNull { it.first == value }?.second ?: value, Modifier.weight(1f, fill = false),
                    color = secondary, textAlign = TextAlign.End,
                )
                Icon(Icons.Default.ArrowDropDown, null, tint = secondary)
            }
            DropdownMenu(open, { open = false }) {
                options.forEach { (v, text) ->
                    DropdownMenuItem({ Text(text, fontWeight = if (v == value) FontWeight.Bold else null) }, { open = false; onPick(v) })
                }
            }
        }
    }
}

@Composable
fun Segmented(options: List<Pair<String, String>>, value: String, onPick: (String) -> Unit) =
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
        options.forEachIndexed { i, (v, text) ->
            SegmentedButton(v == value, { onPick(v) }, SegmentedButtonDefaults.itemShape(i, options.size), icon = {}, contentPadding = PaddingValues(4.dp, 8.dp)) {
                Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

@Composable
fun StepLine(label: String, value: Int, range: IntRange, onChange: (Int) -> Unit) = Line {
    Text(label, Modifier.weight(1f))
    FilledTonalIconButton({ onChange(value - 1) }, enabled = value > range.first) { Icon(Icons.Default.Remove, "Diminuer") }
    FilledTonalIconButton({ onChange(value + 1) }, enabled = value < range.last) { Icon(Icons.Default.Add, "Augmenter") }
}

/** Champ de saisie sans majuscule ni correction automatiques (adresses, noms de machines, commandes) */
@Composable
fun InputField(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, hint: String = "", secure: Boolean = false,
    keyboard: KeyboardType = KeyboardType.Text, mono: Boolean = false, singleLine: Boolean = true, minLines: Int = 1,
) = OutlinedTextField(
    value, onChange, modifier.fillMaxWidth(),
    label = { Text(label) }, placeholder = { if (hint.isNotEmpty()) Text(hint) },
    textStyle = if (mono) LocalTextStyle.current.copy(fontFamily = FontFamily.Monospace) else LocalTextStyle.current,
    visualTransformation = if (secure) PasswordVisualTransformation() else VisualTransformation.None,
    keyboardOptions = KeyboardOptions(
        capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
        keyboardType = if (secure) KeyboardType.Password else keyboard,
    ),
    singleLine = singleLine, minLines = minLines, maxLines = if (singleLine) 1 else 8,
)

/** Heure « HH:mm », modifiée dans le sélecteur d'heure de Material */
@Composable
fun TimeLine(value: String, label: String = "Heure", onChange: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Line({ open = true }) {
        Text(label, Modifier.weight(1f))
        Text(value, color = accentColor)
    }
    if (open) {
        val (h, m) = hmParts(value)
        val state = rememberTimePickerState(h, m, is24Hour = true)
        AlertDialog(
            onDismissRequest = { open = false },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) { TimePicker(state) } },
            confirmButton = { TextButton({ open = false; onChange(hmString(state.hour, state.minute)) }) { Text("OK") } },
            dismissButton = { TextButton({ open = false }) { Text("Annuler") } },
        )
    }
}

// ---- Écrans et feuilles
/** Barre du haut ; à gauche, le retour si la pile n'est pas vide, sinon [nav] */
@Composable
fun TopBar(
    title: String, live: Boolean = false, settings: Boolean = false, nav: @Composable () -> Unit = {}, actions: @Composable RowScope.() -> Unit = {},
) = TopAppBar(
    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = {
        if (Hub.path.isEmpty()) nav() else IconButton({ Hub.pop() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
    },
    actions = {
        actions()
        if (live || settings) HubButtons(live)
    },
    colors = TopAppBarDefaults.topAppBarColors(
        containerColor = MaterialTheme.colorScheme.background, scrolledContainerColor = MaterialTheme.colorScheme.background,
    ),
)

/** Écran d'un onglet : barre du haut, liste, tirer pour actualiser */
@Composable
fun Screen(
    title: String, live: Boolean = false, settings: Boolean = false, actions: @Composable RowScope.() -> Unit = {},
    onRefresh: (suspend () -> Unit)? = null, gap: Dp = 18.dp, content: LazyListScope.() -> Unit,
) = Column(Modifier.fillMaxSize()) {
    TopBar(title, live, settings, actions = actions)
    val list = @Composable {
        LazyColumn(
            Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp, 8.dp, 16.dp, 24.dp),
            verticalArrangement = Arrangement.spacedBy(gap), content = content,
        )
    }
    if (onRefresh == null) list() else {
        var busy by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        PullToRefreshBox(busy, { scope.launch { busy = true; try { onRefresh() } finally { busy = false } } }) { list() }
    }
}

/** Feuille plein écran : « Annuler » à gauche, action à droite. Le bouton retour d'Android la ferme. */
@Composable
fun FullSheet(
    title: String, onDismiss: () -> Unit, cancel: String? = "Annuler", action: String? = null, enabled: Boolean = true,
    onAction: () -> Unit = onDismiss, content: @Composable ColumnScope.() -> Unit,
) = androidx.compose.ui.window.Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    val view = LocalView.current
    val light = MaterialTheme.colorScheme.background.luminance() > 0.5f
    SideEffect {
        (view.parent as? DialogWindowProvider)?.window?.let {
            WindowCompat.getInsetsController(it, view).apply { isAppearanceLightStatusBars = light; isAppearanceLightNavigationBars = light }
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                CenterAlignedTopAppBar(
                    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium) },
                    navigationIcon = { cancel?.let { TextButton(onDismiss) { Text(it) } } },
                    actions = { action?.let { TextButton(onAction, enabled = enabled) { Text(it, fontWeight = FontWeight.Bold) } } },
                    windowInsets = WindowInsets(0),
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                )
                Column(
                    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp, 8.dp, 16.dp, 24.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp), content = content,
                )
            }
            ToastHost()
        }
    }
}
