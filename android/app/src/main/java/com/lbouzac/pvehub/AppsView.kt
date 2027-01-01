package com.lbouzac.pvehub

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Portage de ios/Sources/PVEHub/AppsView.swift

/** Ouvre une page web dans le navigateur ; rien d'autre (l'adresse vient du serveur) */
fun openUrl(u: String) {
    if (!Regex("^https?://.+", RegexOption.IGNORE_CASE).matches(u)) return Hub.toast("Adresse invalide").let {}
    try { app.startActivity(Intent(Intent.ACTION_VIEW, u.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    catch (_: ActivityNotFoundException) { Hub.toast("Aucun navigateur installé") }
}

// ---- Logos
private val APP_COLORS = listOf(Blue, Indigo, Purple, Pink, Red, Orange, Green, Teal)
private fun appColor(s: String) = APP_COLORS[(s.fold(7u) { h, c -> h * 31u + c.code.toUInt() } % APP_COLORS.size.toUInt()).toInt()]
private fun csIcon(slug: String) = "https://cdn.jsdelivr.net/gh/selfhst/icons/webp/$slug.webp" // logos du catalogue communautaire
private fun logoSrc(s: String) = when {
    s.isEmpty() -> ""
    s == "pvehub" || s == "pvehub-light" -> API.server + "/icon.png"
    s == "pvehub-dark" -> API.server + "/icon-dark.png"
    s.startsWith("https:") -> s
    else -> csIcon(s)
}

private object Logos {
    private const val SIDE = 192 // pixels : largement assez pour 64 dp
    private const val MAX_BYTES = 3_000_000
    val cache = LruCache<String, ImageBitmap>(200)
    val failed = mutableSetOf<String>() // oubliés au redémarrage de l'app
    private val io = Dispatchers.IO.limitedParallelism(6)

    /** Sans cookie : ces adresses ne sont pas celles de PVE Hub */
    suspend fun load(url: String): ImageBitmap? = cache[url] ?: withContext(io) {
        try {
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8_000
            c.readTimeout = 8_000
            val b = c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("image trop lourde")
                }
                out.toByteArray()
            }
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, size)
            val opts = BitmapFactory.Options().apply { inSampleSize = maxOf(1, maxOf(size.outWidth, size.outHeight) / SIDE) }
            BitmapFactory.decodeByteArray(b, 0, b.size, opts)?.asImageBitmap()
        } catch (_: IOException) {
            null
        } catch (_: ClassCastException) { // adresse ni http ni https
            null
        }
    }.also { if (it != null) cache.put(url, it) else failed += url }
}

/** Initiale sur fond coloré, recouverte par le premier logo qui se charge */
@Composable
fun AppLogo(name: String, sources: List<String>, size: Dp = 60.dp) {
    var img by remember(sources) { mutableStateOf(sources.firstNotNullOfOrNull { Logos.cache[it] }) }
    LaunchedEffect(sources) {
        if (img == null) for (u in sources) if (u.isNotEmpty() && u !in Logos.failed) {
            img = Logos.load(u) ?: continue
            break
        }
    }
    Box(Modifier.size(size).clip(RoundedCornerShape(size * 0.22f)).background(appColor(name)), contentAlignment = Alignment.Center) {
        when (val i = img) {
            null -> Text(name.trim().take(1).uppercase().ifEmpty { "?" }, color = Color.White, fontSize = (size.value * 0.42f).sp, fontWeight = FontWeight.SemiBold)
            else -> Image(i, null, Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).padding(size * 0.12f))
        }
    }
}

@Composable
private fun AppLogo(a: J, size: Dp = 60.dp) {
    val icon2 = a["icon2"].str
    val fav = origin(a["url"].str)?.let { "$it/favicon.ico" }.orEmpty()
    AppLogo(a["name"].str, listOf(logoSrc(a["icon"].str), if (icon2.isEmpty()) "" else csIcon(icon2), fav), size)
}

private fun origin(url: String): String? = runCatching { URI(url) }.getOrNull()?.let { u ->
    u.host?.let { "${u.scheme}://$it${if (u.port > 0) ":${u.port}" else ""}".lowercase() }
}

// ---- Mes apps
@Composable
fun AppsView() {
    var edit by remember { mutableStateOf(false) }
    var follow by rememberSaveable { mutableStateOf<String?>(null) }
    WhileVisible { if (System.currentTimeMillis() - Hub.appsAt > 30_000) Hub.loadApps() }

    fun tap(a: J) {
        val url = a["url"].str
        if (edit) Hub.go { editApp(a) { follow = it } }
        else if (url.isNotEmpty() && !a["off"].bool) openUrl(url)
        else if (Hub.guest(a["guest"].str) != null) Hub.push(Route.Guest(a["guest"].str))
    }

    val apps = Hub.apps
    val mine = apps.orEmpty().filter { it["added"].bool }
    Screen("Apps", settings = true, onRefresh = { Hub.loadApps() }, actions = {
        if (!edit) IconButton({ Hub.push(Route.Store) }) { Icon(Icons.Default.ShoppingBag, "Store") }
        TextButton({ edit = !edit }) { Text(if (edit) "OK" else "Modifier", fontWeight = if (edit) FontWeight.Bold else null) }
    }) {
        if (apps == null) return@Screen item { Group { LoadingRow(Hub.appsErr ?: "Chargement…") } }
        item {
            Group(
                footer = if (mine.isEmpty()) "Touche + et colle l'adresse d'une app, ou choisis-la dans les suggestions."
                else if (edit) "Touche une app pour la renommer, changer son adresse ou son logo, ou la retirer de l'écran." else null,
            ) {
                Line {
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val cols = maxOf(3, (maxWidth / 84.dp).toInt())
                        val cells: List<J?> = mine + null // null : la case « Ajouter »
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            cells.chunked(cols).forEach { row ->
                                Row {
                                    row.forEach { a -> if (a == null) AddTile() else AppTile(a, edit) { tap(a) } }
                                    if (row.size < cols) Spacer(Modifier.weight((cols - row.size).toFloat()))
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Suggestions(apps.filter { !it["added"].bool && !it["custom"].bool }) }
    }
    follow?.let { JobSheet(it) { follow = null } }
}

@Composable
private fun RowScope.Cell(label: String, onClick: () -> Unit, alpha: Float = 1f, color: Color = Color.Unspecified, icon: @Composable () -> Unit) = Column(
    Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick).padding(4.dp).alpha(alpha),
    Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
) {
    icon()
    Text(label, color = color, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun RowScope.AddTile() = Cell("Ajouter", { Hub.go { addApp() } }, color = secondary) {
    Box(Modifier.size(60.dp).background(fill, RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Icon(Icons.Default.Add, null, Modifier.size(32.dp), tint = accentColor)
    }
}

@Composable
private fun RowScope.AppTile(a: J, edit: Boolean, onClick: () -> Unit) = Cell(a["name"].str, onClick, if (a["off"].bool) 0.4f else 1f) {
    Box {
        AppLogo(a)
        if (!a["up"].isNil) Box(
            Modifier.align(Alignment.TopEnd).offset(3.dp, (-3).dp).size(14.dp).background(if (a["up"].bool) Green else Red, CircleShape)
                .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape),
        )
        if (edit) Icon(
            Icons.Default.Edit, null, Modifier.align(Alignment.TopStart).offset((-6).dp, (-6).dp).size(22.dp).background(Gray, CircleShape).padding(4.dp),
            tint = Color.White,
        )
    }
}

@Composable
private fun Suggestions(list: List<J>) = Group("Suggestions", "Programmes et conteneurs Docker trouvés sur tes machines allumées.") {
    val searching = !Hub.appsFull && Hub.appsErr == null
    list.forEach { a ->
        Line {
            AppLogo(a, 40.dp)
            Column(Modifier.weight(1f)) {
                Text(a["name"].str, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val m = Hub.guest(a["guest"].str)?.let { "${guestTitle(it)} · ${kind(it["type"].str)} ${it["vmid"].str}" }
                val tail = if (a["off"].bool) "arrêtée" else a["url"].str.replace(Regex("^https?://"), "").ifEmpty { "sans page web" }
                Sub(listOfNotNull(m, tail).joinToString(" · "), maxLines = 1)
            }
            TextButton({ Hub.go { Hub.saveApp(mapOf("op" to "edit", "id" to a.id, "added" to true)) } }) { Text("Ajouter", fontWeight = FontWeight.Bold) }
        }
    }
    if (list.isEmpty()) LoadingRow(
        if (searching) "Recherche sur tes machines…" else if (Hub.appsScan) "Rien de plus trouvé sur tes machines."
        else "Active la section Commandes pour détecter les apps de tes machines.",
    )
    if (Hub.appsScan && !searching) ButtonLine("Rechercher à nouveau") { Hub.appsFull = false; Hub.appsErr = null; Hub.go { Hub.loadApps(rescan = true) } }
}

private suspend fun editApp(a: J, onJob: (String) -> Unit) {
    suspend fun save(vararg v: Pair<String, Any?>) = Hub.saveApp(mapOf("op" to "edit", "id" to a.id) + v)
    val acts = buildList<Triple<String, Boolean, suspend () -> Unit>> {
        add(Triple("Renommer", false) {
            Dialog.form("Renommer", "Laisse vide pour revenir au nom d'origine.", listOf(Dialog.Field("Nom", a["name"].str)))?.let { save("name" to it[0].trim()) }
        })
        add(Triple("Changer l'adresse", false) {
            Dialog.form("Adresse", null, listOf(Dialog.Field("http://…", a["url"].str, keyboard = KeyboardType.Uri)))?.let { v ->
                save("url" to v[0].trim().let { if (it.isEmpty()) "" else withScheme(it) })
            }
        })
        add(Triple("Changer le logo", false) { changeLogo(a) { save("icon" to it) } })
        if (a["custom"].bool) add(Triple("Supprimer", true) { Hub.saveApp(mapOf("op" to "delete", "id" to a.id)) })
        else add(Triple("Retirer de l'écran", false) { save("added" to false) })
        if (!a["store"].isNil) add(Triple("Désinstaller l'app…", true) { uninstall(a, onJob) })
    }
    acts.getOrNull(Dialog.actions(a["name"].str, a["url"].str.ifEmpty { "Sans interface web" }, acts.map { it.first to it.second }))?.third?.invoke()
}

private suspend fun changeLogo(a: J, save: suspend (String) -> Unit) {
    if (a["icon"].str.startsWith("pvehub")) { // PVE Hub : son logo clair ou sombre
        when (Dialog.actions("Logo de PVE Hub", null, listOf("Clair" to false, "Sombre" to false, "Autre logo…" to false))) {
            0 -> return save("pvehub")
            1 -> return save("pvehub-dark")
            -1 -> return
        }
    }
    Dialog.form(
        "Logo", "Le nom d'un logo de selfh.st/icons (ex. vaultwarden), ou l'adresse https d'une image. Laisse vide pour revenir au logo détecté.",
        listOf(Dialog.Field("jellyfin", a["icon"].str)),
    )?.let { save(it[0].trim()) }
}

private suspend fun uninstall(a: J, onJob: (String) -> Unit) {
    val i = Dialog.actions(
        "Désinstaller ${a["name"].str} ?", "Le conteneur ${a["store"].str} et ses disques seront supprimés.",
        listOf("Sauvegarder puis supprimer" to true, "Supprimer sans sauvegarde" to true),
    )
    if (i >= 0) startJob("/api/store/uninstall", mapOf("vmid" to a["store"].int, "backup" to (i == 0)), mapOf("kind" to "uninstall", "name" to a["name"].str), onJob)
}

/** Lance un travail du Store et le suit ; false si le serveur refuse */
private suspend fun startJob(path: String, body: Map<String, Any?>, job: Map<String, Any?>, onJob: (String) -> Unit): Boolean = try {
    val id = API.post(path, body)["job"].str
    Hub.addJob(mapOf("id" to id, "status" to "running") + job)
    onJob(id)
    true
} catch (e: APIError) {
    Hub.fail(e, 6.0)
    false
}

private suspend fun addApp() {
    val v = Dialog.form(
        "Ajouter une app", "Son adresse, par exemple 192.168.1.20:8096. Le nom est facultatif.",
        listOf(Dialog.Field("http://192.168.1.20:8096", keyboard = KeyboardType.Uri), Dialog.Field("Nom (facultatif)")),
    ) ?: return
    if (v[0].isBlank()) return
    val url = withScheme(v[0].trim())
    val name = v[1].trim()
    val here = origin(url) ?: run { Hub.toast("Adresse invalide"); return }
    // une app déjà détectée à cette adresse : on la garde (logo, état, machine)
    val hit = Hub.apps.orEmpty().firstOrNull { !it["custom"].bool && origin(it["url"].str) == here }
    if (hit == null) Hub.saveApp(mapOf("op" to "add", "name" to name.ifEmpty { URI(url).host }, "url" to url))
    else Hub.saveApp(buildMap {
        put("op", "edit"); put("id", hit.id); put("added", true)
        if (name.isNotEmpty()) put("name", name)
        if (url != hit["url"].str) put("url", url)
    })
}

// ---- Store : applications à installer (communauté + modèles officiels TurnKey)
@Composable
fun StoreView() {
    var src by rememberSaveable { mutableStateOf("community") }
    var tag by rememberSaveable { mutableStateOf("") }
    var q by rememberSaveable { mutableStateOf("") }
    val items = remember { mutableStateMapOf<String, J>() }
    var err by remember { mutableStateOf<String?>(null) }
    var removed by remember { mutableStateOf(emptyList<J>()) }
    var item by remember { mutableStateOf<J?>(null) }
    var follow by rememberSaveable { mutableStateOf<String?>(null) }

    suspend fun load(s: String, refresh: Boolean = false) {
        try {
            items[s] = API.get("/api/store", mapOf("source" to s) + if (refresh) mapOf("refresh" to "1") else emptyMap())
            err = null
        } catch (e: APIError) {
            err = e.message
        }
    }
    suspend fun loadRemoved() { removed = tryGet { API.get("/api/store/removed") }?.get("items")?.arr.orEmpty() }

    val cat = items[src]
    WhileVisible(src, cat?.get("building")?.bool) {
        if (items[src] == null) load(src)
        while (items[src]?.get("building")?.bool == true) { delay(3000); load(src) } // catalogue en préparation
    }
    LaunchedEffect(follow == null) { if (follow == null) loadRemoved() }

    val all = cat?.get("items")?.arr.orEmpty()
    val tags = remember(cat) {
        all.flatMap { it["tags"].strs }.filter { it != "officiel" }.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.take(14).map { it.key }
    }
    val list = remember(cat, tag, q) {
        val s = q.trim().lowercase()
        all.filter { i ->
            val t = i["tags"].strs
            (tag.isEmpty() || tag in t) &&
                (s.isEmpty() || s in i["name"].str.lowercase() || s in i.id || t.any { s in it } || s in i["desc"].str.lowercase())
        }
    }
    val running = Hub.storeJobs.values.map { J(it) }.filter { it["status"].str == "running" }
    val preparing = cat?.get("building")?.bool == true && all.isEmpty()
    val message = when {
        cat == null -> err ?: "Chargement…"
        preparing -> "Préparation du catalogue (première fois, quelques secondes)…"
        all.isEmpty() && !cat["error"].isNil -> cat["error"].str
        list.isEmpty() -> "Aucune app ne correspond"
        else -> null
    }

    Screen("Store", gap = 0.dp, actions = {
        if (src == "community") TextButton({ items.remove(src); Hub.go { load("community", refresh = true) } }) { Text("Actualiser") }
    }) {
        item {
            Column(Modifier.padding(bottom = 14.dp), Arrangement.spacedBy(8.dp)) {
                InputField(q, { q = it }, "Rechercher une app")
                Segmented(listOf("community" to "Communauté", "turnkey" to "Officiel", "createur" to "Créateur"), src) { src = it; tag = ""; err = null }
                if (tags.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                    (listOf("") + tags).forEach { t -> FilterChip(tag == t, { tag = t }, { Text(t.ifEmpty { "Toutes" }) }) }
                }
            }
        }
        if (running.isNotEmpty()) item {
            Box(Modifier.padding(bottom = 18.dp)) {
                Group {
                    running.forEach { j ->
                        LinkRow(Icons.Default.Download, accentColor, "${jobWord(j["kind"].str).first} de ${j["name"].str}…", "Touche pour suivre", onClick = { follow = j.id })
                    }
                }
            }
        }
        if (removed.isNotEmpty()) item {
            Box(Modifier.padding(bottom = 18.dp)) {
                Group("Désinstallées") {
                    removed.forEach { r ->
                        LinkRow(
                            Icons.Default.SaveAlt, Gray, r["name"].str, "Sauvegarde du ${removedAt(r)} · CT ${r["vmid"].str}",
                            onClick = { Hub.go { restoreApp(r, { loadRemoved() }) { follow = it } } },
                        ) { Pill("Réinstaller") }
                    }
                }
            }
        }
        if (message != null) item { Group { LoadingRow(message) } }
        else itemsIndexed(list.take(120), key = { _, i -> "$src/${i.id}" }) { n, i ->
            // une ligne par élément : seuls les logos visibles se chargent
            val last = n == minOf(list.size, 120) - 1
            val r = 14.dp
            Column(Modifier.clip(RoundedCornerShape(if (n == 0) r else 0.dp, if (n == 0) r else 0.dp, if (last) r else 0.dp, if (last) r else 0.dp))) {
                Line({ item = i }) {
                    AppLogo(i["name"].str, if (src == "community") listOf(csIcon(i.id)) else emptyList(), 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(i["name"].str, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Sub(
                            if (src != "community") i["desc"].str.ifEmpty { i["os"].str }
                            else listOf(i["tags"].strs.joinToString(", "), resources(i)).filter { it.isNotEmpty() }.joinToString(" · "),
                            maxLines = 1,
                        )
                    }
                    Chevron()
                }
                if (!last) HorizontalDivider()
            }
        }
        item {
            val count = if (cat == null || preparing) "" else if (list.size > 120) "${list.size} apps : affine la recherche pour voir les autres. " else "${plural(list.size, "app")}. "
            Footer(
                count + when (src) {
                    "community" -> "Scripts de la communauté Proxmox VE Helper-Scripts (non officiels), installés avec leurs réglages par défaut."
                    "createur" -> "Apps publiées par l'auteur de PVE Hub, installées par leur script dans un nouveau conteneur."
                    else -> "Modèles officiels de Proxmox (appliances TurnKey Linux), installés par l'API de Proxmox."
                },
            )
        }
    }
    item?.let { i -> StoreItemSheet(i, src, cat?.get("exec")?.bool ?: false, { item = null }) { follow = it } }
    follow?.let { JobSheet(it) { follow = null } }
}

private fun removedAt(r: J) = whenTs(r["ctime"].opt ?: r["at"].num)

private suspend fun restoreApp(r: J, reload: suspend () -> Unit, onJob: (String) -> Unit) {
    val i = Dialog.actions(
        "Réinstaller ${r["name"].str} ?",
        "Le conteneur est recréé à partir de sa sauvegarde du ${removedAt(r)}, tel qu'il était à la désinstallation, puis démarré.",
        listOf("Réinstaller" to false, "Retirer de la liste" to true),
    )
    if (i == 0) startJob("/api/store/restore", mapOf("id" to r.id), mapOf("kind" to "restore", "name" to r["name"].str), onJob)
    if (i == 1) {
        try { API.post("/api/store/restore", mapOf("id" to r.id, "forget" to true)) } catch (e: APIError) { Hub.fail(e) }
        reload()
    }
}

private fun resources(i: J): String {
    val ram = i["ram"]
    return listOfNotNull(
        plural(i["cpu"].int, "cœur").takeIf { i["cpu"].int > 0 },
        (if (ram.int >= 1024) "${J(ram.num / 1024).str} Go" else "${ram.int} Mo").takeIf { ram.int > 0 },
        "${i["disk"].int} Go disque".takeIf { i["disk"].int > 0 },
    ).joinToString(" · ")
}
private fun jobWord(kind: String): Pair<String, String> = when (kind) {
    "uninstall" -> "Désinstallation" to "Désinstallé"
    "restore" -> "Réinstallation" to "Réinstallé"
    "cleanup" -> "Suppression" to "Supprimé"
    else -> "Installation" to "Installé"
}

private val SIZES = listOf("cpu" to "Cœurs", "ram" to "Mémoire (Mo)", "disk" to "Disque (Go)")

@Composable
fun StoreItemSheet(item: J, src: String, exec: Boolean, onDismiss: () -> Unit, onJob: (String) -> Unit) {
    val community = src == "community"
    val script = src != "turnkey" // community et createur : un script lancé en root sur l'hôte
    val own = src == "createur" // ces apps imposent leurs ressources et le DHCP
    val fields = item["fields"].arr
    var opts by remember { mutableStateOf<List<J>?>(null) }
    var node by remember { mutableStateOf("") }
    var storage by remember { mutableStateOf("") }
    var tstorage by remember { mutableStateOf("") }
    var bridge by remember { mutableStateOf("") }
    val vals = remember { mutableStateMapOf<String, String>().apply { fields.forEach { put(it["name"].str, it["default"].str) } } } // réglages obligatoires du script
    val size = remember { mutableStateMapOf<String, String>().apply { SIZES.forEach { (k, _) -> if (item[k].int > 0) put(k, item[k].str) } } }
    var fixedIp by remember { mutableStateOf(!own) } // adresse fixe (proposée par le serveur) ou DHCP
    var ip by remember { mutableStateOf("") }
    var gateway by remember { mutableStateOf("") }
    var ipBusy by remember { mutableStateOf(false) }
    var ipFound by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val o = opts?.firstOrNull { it["node"].str == node }

    fun pick(n: J) {
        val r = n["rootdir"].strs
        val t = n["vztmpl"].strs
        val b = n["bridges"].strs
        node = n["node"].str
        storage = r.firstOrNull { Regex("lvm|zfs", RegexOption.IGNORE_CASE).containsMatchIn(it) } ?: r.firstOrNull().orEmpty()
        tstorage = if ("local" in t) "local" else t.firstOrNull().orEmpty()
        bridge = if ("vmbr0" in b) "vmbr0" else b.firstOrNull().orEmpty()
    }
    LaunchedEffect(Unit) {
        try {
            val l = Hub.storeOpts ?: API.get("/api/store/options")["nodes"].arr.also { Hub.storeOpts = it }
            l.firstOrNull()?.let(::pick)
            opts = l
        } catch (e: APIError) {
            Hub.fail(e)
            onDismiss()
        }
    }
    // relancé (et le précédent annulé) à chaque changement de nœud ou de pont
    if (!own) LaunchedEffect(node, bridge) {
        if (node.isEmpty() || bridge.isEmpty()) return@LaunchedEffect
        ip = ""; gateway = ""; ipFound = false; ipBusy = true
        val r = tryGet { API.get("/api/store/ip", mapOf("node" to node, "bridge" to bridge)) }
        ipBusy = false
        if (ip.isEmpty()) { ip = r?.get("ip")?.str.orEmpty(); ipFound = ip.isNotEmpty() } // sinon l'utilisateur n'a pas attendu
        if (gateway.isEmpty()) gateway = r?.get("gateway")?.str.orEmpty()
        if (ip.isEmpty()) fixedIp = false
    }

    suspend fun install() {
        if (script && !Dialog.confirm(
                "Installer ${item["name"].str} ?", "Le script ${if (community) "communautaire" else "d'installation"} va s'exécuter en root sur ton serveur.", "Installer",
            )) return
        busy = true
        val body = vals + mapOf("source" to src, "id" to item.id, "node" to node, "storage" to storage, "tstorage" to tstorage, "bridge" to bridge) +
            (if (own) emptyMap() else size) + (if (fixedIp) mapOf("ip" to ip.trim(), "gateway" to gateway.trim()) else emptyMap())
        startJob("/api/store/install", body, mapOf("name" to item["name"].str, "source" to src)) { onDismiss(); onJob(it) }
        busy = false
    }

    FullSheet(item["name"].str, onDismiss, cancel = "Fermer") {
        Group {
            Line {
                AppLogo(item["name"].str, if (community) listOf(csIcon(item.id)) else emptyList(), 64.dp)
                Column(Modifier.weight(1f)) {
                    Text(item["name"].str, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Sub(if (community) "Script communautaire" else if (script) "App du créateur" else "Modèle officiel · TurnKey")
                }
                if (item["site"].str.isNotEmpty()) TextButton({ openUrl(item["site"].str) }) { Text("Site") }
            }
            if (item["desc"].str.isNotEmpty()) Line { Text(item["desc"].str) }
        }
        Group {
            if (own) InfoLine("Ressources", resources(item).ifEmpty { "—" })
            InfoLine("Système", item["os"].str.ifEmpty { "—" })
            if (script) InfoLine("Catégories", item["tags"].strs.joinToString(", ").ifEmpty { "—" })
        }
        if (fields.isNotEmpty()) Group("Réglages obligatoires", "Cette app ne peut pas s'installer sans ces valeurs.") {
            fields.forEach { f ->
                val k = f["name"].str
                val choices = f["options"].strs
                if (choices.isNotEmpty()) PickLine(
                    f["label"].str,
                    (if (f["default"].str.isEmpty()) listOf("" to "Choisir…") else emptyList()) + choices.map { it to if (it == "yes") "Oui" else it },
                    vals[k].orEmpty(),
                ) { vals[k] = it }
                else Line { InputField(vals[k].orEmpty(), { vals[k] = it }, f["label"].str, hint = f["hint"].str, secure = f["secret"].bool) }
            }
        }
        Group(
            "Installation",
            if (community) "Ce script de la communauté s'exécute en root sur ton serveur et crée un nouveau conteneur avec ses réglages par défaut (environ 2 à 10 minutes)."
            else if (script) "Le script d'installation de l'app s'exécute en root sur ton serveur et crée un nouveau conteneur (environ 5 à 10 minutes). Lis la fin du journal : elle donne l'adresse et, s'il y en a un, le mot de passe."
            else "Proxmox télécharge le modèle puis crée et démarre un nouveau conteneur. Un mot de passe root sera généré.",
        ) {
            val l = opts
            if (l == null) LoadingRow() else {
                if (l.size > 1) PickLine("Nœud", l.map { it["node"].str to it["node"].str }, node) { n -> l.firstOrNull { it["node"].str == n }?.let(::pick) }
                Choice("Disque du conteneur", o?.get("rootdir"), storage) { storage = it }
                Choice("Modèles", o?.get("vztmpl"), tstorage) { tstorage = it }
                Choice("Réseau", o?.get("bridges"), bridge) { bridge = it }
            }
        }
        if (!own) Column {
            Group("Ressources") {
                SIZES.forEach { (k, label) -> Line { InputField(size[k].orEmpty(), { size[k] = it }, label, hint = "par défaut", keyboard = KeyboardType.Number) } }
            }
            if (resources(item).isNotEmpty()) Footer("Conseillé : ${resources(item)}.")
            if (SIZES.any { (k, _) -> size[k]?.toIntOrNull()?.let { it < item[k].int } == true }) Footer("En dessous, l'installation peut échouer.", MaterialTheme.colorScheme.onSurface)
            val free = o?.get("free")?.get(storage)?.opt
            if (free != null && (size["disk"]?.toDoubleOrNull() ?: 0.0) * 1_073_741_824 > free) Footer("Il ne reste que ${fb(free)} sur $storage.", Red)
        }
        if (!own && opts != null) Group(
            "Adresse IP",
            if (!fixedIp) "Ta box choisit l'adresse : elle peut changer."
            else if (ipBusy) "Recherche d'une adresse libre…"
            else if (ipFound) "Cette adresse est libre en ce moment. Tu peux la modifier ; choisis-la hors de la plage DHCP de ta box."
            else "Aucune adresse à proposer sur ce réseau : saisis-la, ou choisis Automatique.",
        ) {
            PickLine("Type", listOf("fixe" to "Fixe", "dhcp" to "Automatique (DHCP)"), if (fixedIp) "fixe" else "dhcp") { fixedIp = it == "fixe" }
            if (fixedIp) {
                Line { InputField(ip, { ip = it }, "Adresse", hint = if (ipBusy) "recherche…" else "192.168.1.210/24", keyboard = KeyboardType.Uri) }
                Line { InputField(gateway, { gateway = it }, "Passerelle", hint = if (ipBusy) "recherche…" else "192.168.1.1", keyboard = KeyboardType.Uri) }
            }
        }
        Column {
            val ready = (!script || exec) && storage.isNotEmpty() && tstorage.isNotEmpty() && fields.all { !vals[it["name"].str].isNullOrBlank() } &&
                (!fixedIp || (ip.isNotBlank() && gateway.isNotBlank()))
            Button({ Hub.go { install() } }, Modifier.fillMaxWidth(), enabled = ready && !busy) { Text("Installer", fontWeight = FontWeight.Bold) }
            if (script && !exec) Footer("Active la section Commandes pour installer depuis l'app.")
        }
        if (community) Group(footer = "Pour choisir toi-même les réglages : colle cette commande dans le Shell de Proxmox et prends « Advanced ».") {
            ButtonLine("Copier la commande (pour la console)") {
                copyText("bash -c \"$(curl -fsSL https://raw.githubusercontent.com/community-scripts/ProxmoxVE/main/ct/${item.id}.sh)\"")
            }
        }
    }
}

@Composable
private fun Choice(label: String, values: J?, value: String, onPick: (String) -> Unit) {
    val l = values?.strs.orEmpty()
    if (l.isEmpty()) InfoLine(label, "aucun", Red) else PickLine(label, l.map { it to it }, value, onPick)
}

/** Suivi d'une installation, désinstallation ou réinstallation */
@Composable
fun JobSheet(firstId: String, onDismiss: () -> Unit) {
    var id by remember { mutableStateOf(firstId) } // remplacé par le nouveau travail après « Réessayer » ou « Supprimer »
    val job = J(Hub.storeJobs[id])
    val status = job["status"].str
    val kind = job["kind"].str
    val done = status != "running"
    val (doing, did) = jobWord(kind)
    val vmid = job["vmid"].str
    val password = job["password"].str
    val leftover = job["leftover"].int

    WhileVisible(id) { pollJob(id) }

    suspend fun failed(retry: Boolean) {
        val name = job["name"].str
        if (!Dialog.confirm(
                if (retry) "Réessayer $name ?" else "Supprimer le conteneur $leftover ?",
                if (leftover > 0) "Le conteneur $leftover et ses disques seront supprimés définitivement." else null,
                if (retry) "Réessayer" else "Supprimer", danger = leftover > 0,
            )) return
        val op = if (retry) "retry" else "cleanup"
        val old = id
        startJob("/api/store/failed", mapOf("id" to old, "op" to op), mapOf("name" to name, "source" to job["source"].str, "kind" to if (retry) "" else op)) {
            Hub.storeJobs.remove(old)
            Hub.saveJobs()
            id = it
        }
    }

    FullSheet(job["name"].str, onDismiss, cancel = null, action = if (done) "OK" else "Masquer") {
        Group(
            footer = if (password.isNotEmpty() && done) "Dernière étape : dans Proxmox, ouvre la Console du conteneur $vmid et connecte-toi en root avec ce mot de passe. L'assistant TurnKey te demande alors les mots de passe de l'application et termine sa configuration. Note ce mot de passe : il ne sera plus affiché."
            else if (status != "done" || kind == "cleanup") null
            else if (kind == "uninstall") "Avec une sauvegarde, l'app reste réinstallable depuis le Store (section « Désinstallées »)."
            else "L'app apparaîtra dans l'onglet Apps (Modifier → toucher l'app pour la désinstaller).",
        ) {
            Line {
                Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                    Text(if (!done) "⏳ $doing en cours…" else if (status == "done") "✅ $did" else "❌ Échec")
                    if (job["error"].str.isNotEmpty()) Sub(job["error"].str, Red)
                    if (vmid.isNotEmpty()) Sub("Conteneur $vmid")
                }
            }
            if (job["url"].str.isNotEmpty() && kind != "uninstall") ButtonLine("Ouvrir ${job["url"].str}") { openUrl(job["url"].str) }
            if (password.isNotEmpty()) {
                Line {
                    Text("Mot de passe root", Modifier.weight(1f))
                    SelectionContainer { Text(password, fontFamily = FontFamily.Monospace, textAlign = TextAlign.End) }
                }
                ButtonLine("Copier le mot de passe") { copyText(password) }
            }
        }
        if (status == "error" && (job["retry"].bool || leftover > 0)) Group(
            footer = if (leftover > 0) "L'installation ratée a laissé le conteneur $leftover. « Réessayer » le supprime d'abord." else null,
        ) {
            if (job["retry"].bool) ButtonLine("Réessayer avec les mêmes réglages") { Hub.go { failed(true) } }
            if (leftover > 0) ButtonLine("Supprimer le conteneur $leftover", Red) { Hub.go { failed(false) } }
        }
        Group("Journal") {
            val log = job["log"].strs.takeLast(40).joinToString("\n").ifEmpty { "…" }
            val scroll = rememberScrollState()
            LaunchedEffect(log, scroll.maxValue) { scroll.scrollTo(scroll.maxValue) }
            Line {
                SelectionContainer(Modifier.height(260.dp).fillMaxWidth().verticalScroll(scroll)) {
                    Text(log, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private suspend fun pollJob(id: String) {
    while (J(Hub.storeJobs[id])["status"].str == "running") {
        delay(2000)
        val new = try {
            API.get("/api/store/job", mapOf("id" to id)).dict
        } catch (_: NetworkError) {
            continue // réseau coupé un instant : le travail continue sur le serveur
        } catch (e: APIError) {
            mapOf("status" to "error", "error" to e.message)
        }
        Hub.storeJobs[id] = Hub.storeJobs[id].orEmpty() + new
        val j = J(Hub.storeJobs[id])
        if (j["status"].str != "running") {
            Hub.saveJobs()
            if (j["status"].str == "done") Hub.toast("✅ ${j["name"].str} ${jobWord(j["kind"].str).second.lowercase()}")
            Hub.go { Hub.loadApps() }
        }
    }
}
