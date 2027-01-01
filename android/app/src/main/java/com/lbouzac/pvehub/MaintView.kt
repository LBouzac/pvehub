package com.lbouzac.pvehub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

// Portage de ios/Sources/PVEHub/MaintView.swift

/** [job] null : nouvelle sauvegarde planifiée */
class BkEdit(val job: J?)

// ---- Maintenance : sauvegardes, disques, mises à jour
@Composable
fun MaintView() {
    var editing by remember { mutableStateOf<BkEdit?>(null) }
    WhileVisible { // pendant la recherche des mises à jour : on repasse toutes les 3 s
        Hub.loadMaint()
        while (true) {
            delay(3000)
            if (Hub.mU?.get("scanning")?.bool == true || Hub.mJobs.keys.any(Hub::updating)) Hub.loadMaint()
        }
    }
    Screen("Maintenance", onRefresh = { Hub.loadMaint(refresh = true) }, actions = {
        TextButton({
            Hub.mB = null; Hub.mD = null; Hub.mU = J(mapOf("scanning" to true))
            Hub.go { Hub.loadMaint(refresh = true) }
        }) { Text("Actualiser") }
    }) {
        item { BackupJobs { editing = it } }
        item { LastBackups() }
        item { Disks() }
        item { Updates() }
    }
    editing?.let { BackupJobEditor(it) { editing = null } }
}

@Composable
private fun BackupJobs(onEdit: (BkEdit) -> Unit) = Group("Sauvegardes planifiées") {
    val b = Hub.mB ?: return@Group LoadingRow()
    if (!b["error"].isNil) return@Group LoadingRow(b["error"].str)
    val jobs = b["jobs"].arr
    if (jobs.isEmpty()) LinkRow(Icons.Default.SaveAlt, Red, "Aucune sauvegarde planifiée")
    jobs.forEach { j ->
        val on = j["enabled"].bool
        val sub = "${bkWho(j)} → ${j["storage"].str.ifEmpty { "?" }}" + (if (j["keep"].int > 0) " · garde ${j["keep"].int}" else "") +
            if (j["comment"].str.isEmpty()) "" else " · ${j["comment"].str}"
        LinkRow(Icons.Default.SaveAlt, if (on) Green else Gray, scheduleFr(j["schedule"].str), sub, onClick = { Hub.go { jobMenu(j, onEdit) } }) {
            if (!on) Pill("en pause")
        }
    }
    LinkRow(Icons.Default.Add, accentColor, "Nouvelle sauvegarde planifiée", onClick = {
        if (b["storages"].arr.isEmpty()) Hub.toast("Aucun stockage de sauvegarde trouvé") else onEdit(BkEdit(null))
    })
    b["failed"].arr.forEach { f ->
        val who = f["vmid"].str.let { if (it.isEmpty()) "" else "Machine $it · " }
        LinkRow(Icons.Default.Close, Red, "Échec ${whenTs(f["starttime"].num)}", who + f["status"].str)
    }
}

@Composable
private fun LastBackups() = Group(
    "Dernière sauvegarde", "Vert : moins de 7 jours. Orange : plus ancienne. Rouge : aucune. Touche une machine pour la sauvegarder maintenant.",
) {
    val b = Hub.mB ?: return@Group LoadingRow()
    if (!b["error"].isNil) return@Group LoadingRow(b["error"].str)
    if (b["guests"].arr.isEmpty()) LoadingRow("Aucune machine")
    b["guests"].arr.forEach { g ->
        Line({ if (Hub.guest(g.id) != null) Hub.push(Route.Guest(g.id)) }) {
            Dot(when (Hub.bkState(g)) { "ok" -> Green; "old" -> Orange; else -> Red })
            Column(Modifier.weight(1f)) {
                Text("${guestTitle(g)} · ${kind(g["type"].str)} ${g["vmid"].str}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                val l = g["last"]
                Sub(if (l.isNil) "Jamais sauvegardée" else "${ago(l["ctime"].num)} · ${fb(l["size"].num)} · ${l["storage"].str}")
            }
            if (!g["planned"].bool) Pill("non planifiée")
        }
    }
}

@Composable
private fun Disks() = Group(
    "Disques", "État SMART lu par Proxmox. L'usure concerne les SSD (100 % = fin de vie annoncée). Alerte si un disque est en panne, usé à 90 % ou trop chaud.",
) {
    val d0 = Hub.mD ?: return@Group LoadingRow()
    val list = d0["disks"].arr
    if (list.isEmpty()) LoadingRow(d0["error"].str.ifEmpty { "Aucun disque trouvé" })
    val many = list.distinctBy { it["node"].str }.size > 1
    list.forEach { d ->
        val s = Hub.diskState(d)
        val unknown = d["health"].str == "UNKNOWN"
        val type = d["type"].str
        val sub = listOfNotNull(
            d["dev"].str, fb(d["size"].num), type.uppercase().takeIf { type != "unknown" },
            d["wearout"].opt?.let { "usure ${it.roundToInt()} %" }, d["temp"].opt?.let { "${it.toInt()} °C" },
        ).filter { it.isNotEmpty() }.joinToString(" · ")
        LinkRow(
            Icons.Default.Storage, if (s.bad) Red else if (unknown) Gray else Green, d["model"].str + if (many) " · ${d["node"].str}" else "",
            sub, if (s.hot) Red else secondary,
        ) {
            val state = if (s.failed) "En panne" else if (s.bad) "À surveiller" else if (unknown) "Inconnu" else "OK"
            if (s.bad) Pill(state, Red, Color.White) else Pill(state)
        }
    }
}

@Composable
private fun Updates() = Group(
    "Mises à jour",
    Hub.mU?.get("checked_at")?.opt?.let { "Vérifié ${ago(it)}. " }.orEmpty() +
        "Un snapshot est pris avant chaque mise à jour pour pouvoir revenir en arrière. Pour une VM, l'agent QEMU doit être installé et actif (qemu-guest-agent).",
) {
    val u = Hub.mU ?: return@Group LoadingRow()
    if (!u["error"].isNil && u["cts"].isNil) return@Group LoadingRow(u["error"].str)
    val scanning = u["scanning"].bool
    val host = u["host"]
    if (scanning) LoadingRow("Recherche des mises à jour… (jusqu'à 2 min)")
    if (!host.isNil) {
        val pkgs = host["packages"].strs
        LinkRow(
            Icons.Default.Dns, Gray, "Hôte ${Hub.nodes.firstOrNull()?.get("node")?.str.orEmpty()}",
            if (pkgs.isEmpty()) "À jour ✓" else "${plural(pkgs.size, "paquet")} · à faire dans le Shell de Proxmox", onClick = { Hub.go { hostMenu(pkgs) } },
        )
    }
    u["cts"].arr.forEach { CtRow(it) }
    if (!scanning && u["cts"].arr.isEmpty() && host.isNil) LoadingRow("Aucune machine allumée")
    val todo = toUpdate()
    if (todo.size > 1) LinkRow(Icons.Default.Sync, accentColor, "Tout mettre à jour (${todo.size} machines)", onClick = { Hub.go { updateAll() } })
}

private fun toUpdate() = Hub.ctsToUpdate.filter { c -> c["vmid"].str.let { !Hub.updating(it) && Hub.mJobs[it]?.get("status")?.str != "done" } }

@Composable
private fun CtRow(c: J) {
    val job = Hub.mJobs[c["vmid"].str]
    val st = job?.get("status")?.str
    val n = c["packages"].arr.size
    val pm = c["pm"].str
    val type = c["type"].str.ifEmpty { "lxc" }
    val sub = when {
        st == "snapshot" -> "⏳ Snapshot…"
        st == "upgrade" || st == "start" -> "⏳ Mise à jour en cours…"
        st == "done" -> "✓ Mis à jour" + job["snapshot"].str.let { if (it.isEmpty()) "" else " · snapshot $it" }
        st == "error" -> "✕ " + job["error"].str
        pm.isEmpty() && type == "qemu" -> "Agent QEMU absent, ou système non pris en charge"
        pm.isEmpty() || pm == "none" -> "Gestionnaire de paquets inconnu"
        n > 0 -> "${plural(n, "paquet")} à mettre à jour · $pm"
        else -> "À jour ✓"
    }
    LinkRow(
        guestIcon(type), if (n > 0 && job == null) Orange else Teal, "${guestTitle(c)} · ${kind(type)} ${c["vmid"].str}", sub,
        if (st == "error") Red else secondary, onClick = { Hub.go { ctMenu(c) } },
    )
}

private suspend fun jobMenu(j: J, onEdit: (BkEdit) -> Unit) {
    val on = j["enabled"].bool
    when (Dialog.actions(scheduleFr(j["schedule"].str), bkWho(j), listOf("Modifier" to false, (if (on) "Mettre en pause" else "Réactiver") to false, "Supprimer" to true))) {
        0 -> onEdit(BkEdit(j))
        1 -> saveBackupJob(mapOf("op" to "toggle", "id" to j.id, "enabled" to !on))
        2 -> if (Dialog.confirm("Supprimer cette sauvegarde planifiée ?", "Les sauvegardes déjà faites sont gardées.", "Supprimer", danger = true))
            saveBackupJob(mapOf("op" to "delete", "id" to j.id))
    }
}

private suspend fun saveBackupJob(body: Map<String, Any?>): Boolean = try {
    Hub.mB = API.post("/api/maint/backupjob", body)
    true
} catch (e: APIError) {
    Hub.fail(e, 6.0)
    false
}

private suspend fun hostMenu(pkgs: List<String>) {
    val i = Dialog.actions(
        "Hôte Proxmox",
        "La mise à jour de l'hôte se fait dans le Shell de Proxmox, pour pouvoir répondre à ses questions :\napt update && apt dist-upgrade",
        listOf("Voir les paquets (${pkgs.size})" to false),
    )
    if (i == 0) showText("Hôte", pkgs.joinToString("\n").ifEmpty { "Aucun paquet" })
}

private suspend fun ctMenu(c: J) {
    val vmid = c["vmid"].str
    if (Hub.updating(vmid)) { Hub.toast("Mise à jour déjà en cours"); return }
    val pkgs = c["packages"].strs
    val see = "Voir les paquets (${pkgs.size})" to false
    val upgrades = if (pkgs.isEmpty()) emptyList() else listOf("Mettre à jour (snapshot avant)" to false, "Mettre à jour sans snapshot" to true)
    val i = Dialog.actions(guestTitle(c), if (pkgs.isEmpty()) "Déjà à jour" else "${plural(pkgs.size, "paquet")} à mettre à jour", upgrades + see)
    if (i == upgrades.size) showText(guestTitle(c), pkgs.joinToString("\n").ifEmpty { "Aucun paquet" })
    else if (i >= 0) upgrade(vmid, snapshot = i == 0)
}

private suspend fun updateAll() {
    val todo = toUpdate().map { it["vmid"].str }
    if (!Dialog.confirm("Mettre à jour ${todo.size} machines ?", "Un snapshot de chacune est pris avant, l'une après l'autre.", "Tout mettre à jour")) return
    for (vmid in todo) if (!Hub.updating(vmid)) upgrade(vmid, snapshot = true)
    Hub.loadMaint()
}

private suspend fun upgrade(vmid: String, snapshot: Boolean) {
    val g = Hub.guestByVmid(vmid) ?: return
    val id = try {
        API.post("/api/maint/upgrade", guestRef(g) + ("snapshot" to snapshot))["job"].str
    } catch (e: APIError) {
        return Hub.fail(e)
    }
    Hub.mJobs[vmid] = J(mapOf("status" to "start"))
    var r: J
    do { // suivi jusqu'à la fin
        delay(3000)
        r = try {
            API.get("/api/maint/job", mapOf("id" to id))
        } catch (_: NetworkError) {
            continue // réseau coupé un instant : la mise à jour continue sur le serveur
        } catch (e: APIError) {
            J(mapOf("status" to "error", "error" to e.message))
        }
        Hub.mJobs[vmid] = r
    } while (Hub.updating(vmid))
    val done = Hub.mJobs[vmid] ?: return
    val error = done["error"].str
    if (done["status"].str == "done") Hub.toast("✅ ${guestTitle(g)} mis à jour")
    else if (snapshot && "Snapshot impossible" in error) {
        if (Dialog.confirm(
                "Snapshot impossible", "Le stockage de ${guestTitle(g)} ne permet pas les snapshots. Mettre à jour quand même, sans retour en arrière possible ?",
                "Mettre à jour sans snapshot", danger = true,
            )) upgrade(vmid, snapshot = false)
    } else Hub.toast("❌ ${error.ifEmpty { "Échec" }}", 6.0)
}

@Composable
fun TextSheetView(sheet: TextSheet) = FullSheet(sheet.title, { Hub.textSheet = null }, cancel = null, action = "OK") {
    SelectionContainer { Text(sheet.text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium) }
}

// ---- Sauvegardes planifiées (tâches vzdump de Proxmox)
private val BK_DAYS = listOf("all" to "Tous les jours", "week" to "Du lundi au vendredi", "weekend" to "Le week-end", "sun" to "Le dimanche")
val BK_MODE = listOf("snapshot" to "Sans arrêt (snapshot)", "suspend" to "Pause pendant la copie", "stop" to "Arrêt pendant la copie")

@Composable
fun BackupJobEditor(edit: BkEdit, onDismiss: () -> Unit) {
    val job = edit.job
    val stores = remember { Hub.mB?.get("storages")?.strs.orEmpty() }
    val parsed = remember { if (job == null) "02:00" to "all" else bkParse(job["schedule"].str) } // null : planification faite dans Proxmox, gardée telle quelle
    var time by remember { mutableStateOf(parsed?.first.orEmpty()) }
    var days by remember { mutableStateOf(parsed?.second.orEmpty()) }
    var storage by remember { mutableStateOf(job?.get("storage")?.str?.takeIf { it in stores } ?: stores.firstOrNull().orEmpty()) }
    var keep by remember { mutableIntStateOf(job?.get("keep")?.int?.takeIf { it > 0 } ?: 7) }
    val keeps = remember { (listOf(3, 7, 14, 30) + keep).distinct() }
    var mode by remember { mutableStateOf(job?.get("mode")?.str.orEmpty().ifEmpty { "snapshot" }) }
    var all by remember { mutableStateOf(job?.get("all")?.bool ?: true) }
    var sel by remember { mutableStateOf(job?.get("vmid")?.str.orEmpty().split(",").mapNotNull { it.trim().toIntOrNull() }.toSet()) }
    var busy by remember { mutableStateOf(false) }

    suspend fun save() {
        if (!all && sel.isEmpty()) { Hub.toast("Choisis au moins une machine"); return }
        busy = true
        val body = buildMap<String, Any?> {
            put("op", if (job == null) "add" else "update")
            put("storage", storage); put("keep", keep); put("mode", mode)
            put("all", all); put("vmids", sel.sorted()); put("enabled", job?.get("enabled")?.bool ?: true)
            if (job != null) put("id", job.id)
            if (parsed != null) { put("time", time); put("days", days) } else put("raw", job?.get("schedule")?.str.orEmpty())
        }
        if (saveBackupJob(body)) onDismiss()
        busy = false
    }

    FullSheet(if (job == null) "Nouvelle sauvegarde" else "Sauvegarde", onDismiss, action = "OK", enabled = !busy, onAction = { Hub.go { save() } }) {
        Group {
            if (parsed != null) {
                TimeLine(time) { time = it }
                PickLine("Jours", BK_DAYS, days) { days = it }
            } else Line {
                Column {
                    Text(scheduleFr(job?.get("schedule")?.str.orEmpty()))
                    Sub("Planification faite dans Proxmox, gardée telle quelle")
                }
            }
            PickLine("Stockage", stores.map { it to it }, storage) { storage = it }
            PickLine("Garder", keeps.map { "$it" to "$it dernières" }, "$keep") { keep = it.toInt() }
            PickLine("Mode", BK_MODE, mode) { mode = it }
        }
        Group(footer = if (all) "Exécutée par Proxmox, même PVE Hub éteint. « Toutes les machines » inclut celles créées plus tard. Au-delà du nombre gardé, les plus anciennes sauvegardes sont supprimées." else null) {
            SwitchLine(all, onChange = { all = it }) {
                Column {
                    Text("Toutes les machines")
                    val ex = job?.get("exclude")?.str.orEmpty()
                    if (ex.isNotEmpty()) Sub("sauf ${ex.replace(",", ", ")} (exclusion faite dans Proxmox)")
                }
            }
        }
        if (!all) Group("Machines") {
            Hub.guests.filter { !it["template"].bool }.sortedBy { it["vmid"].int }.forEach { g ->
                val id = g["vmid"].int
                SwitchLine(id in sel, onChange = { on -> sel = if (on) sel + id else sel - id }) { GuestLabel(g) }
            }
        }
    }
}

// ---- Journal : alertes, connexions, actions
private val J_FILTERS = listOf("" to "Tout", "alert" to "Alertes", "login" to "Connexions", "actions" to "Actions")
private val J_ACTIONS = setOf("security", "store", "update", "report")
private val J_KIND = mapOf(
    "download" to (Icons.Default.Download to Blue), "alert" to (Icons.Default.Notifications to Red), "login" to (Icons.Default.Security to Blue),
    "security" to (Icons.Default.Security to Orange), "store" to (Icons.Default.ShoppingBag to Purple), "update" to (Icons.Default.Refresh to Green),
    "report" to (Icons.Default.ChatBubble to Indigo),
)

@Composable
fun JournalView(filter0: String) {
    var filter by rememberSaveable { mutableStateOf(filter0) }
    var events by remember { mutableStateOf<List<J>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    suspend fun load() {
        try { events = API.get("/api/events")["events"].arr; err = null } catch (e: APIError) { err = e.message; if (events != null) Hub.fail(e) }
    }
    LaunchedEffect(Unit) { load() }

    val list = events.orEmpty().filter { e -> e["kind"].str.let { filter.isEmpty() || if (filter == "actions") it in J_ACTIONS else it == filter } }
    Screen("Journal", onRefresh = { load() }, actions = { TextButton({ Hub.go { load() } }) { Text("Actualiser") } }) {
        item { Segmented(J_FILTERS, filter) { filter = it } }
        if (events == null) item { Group { LoadingRow(err ?: "Chargement…") } }
        else if (list.isEmpty()) item { Group { LoadingRow("Rien pour l'instant.") } }
        list.groupBy { dayLabel(it["ts"].num) }.forEach { (day, l) -> item { Group(day) { l.forEach { JournalRow(it) } } } }
        item { Footer("Les 300 derniers événements sont gardés sur le serveur.") }
    }
}

@Composable
private fun JournalRow(e: J) {
    val kind = e["kind"].str
    val title = e["title"].str
    val (icon, color) = J_KIND[kind] ?: (Icons.Default.Notifications to Gray)
    val link = e["url"].str.trimStart('/', '#')
    Line(if (link.isEmpty()) null else ({ Hub.openLink(link) })) {
        IconBox(icon, if (kind == "login" && !e["ok"].bool) Red else color)
        Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp), Alignment.Start) {
            Text(title)
            val sub = listOf(e["body"].str, e["ua"].str.let { if (it.isEmpty()) "" else uaName(it) }).filter { it.isNotEmpty() }.joinToString(" · ")
            if (sub.isNotEmpty()) Sub(sub)
            if (Hub.hermes && (kind == "alert" || "échec" in title)) FilledTonalButton({
                val at = fullWhen(e["ts"].num)
                val body = e["body"].str.trimEnd('.', ' ', '\n', '\t')
                Hub.chat.ask(
                    "$title ($at). Regarde pourquoi et dis-moi quoi faire.",
                    "Événement du journal de PVE Hub, $at : « $title »${if (body.isEmpty()) "" else " — $body"}.",
                )
            }) { Text("Demander à l'assistant") }
        }
        Sub(hm(e["ts"].num))
    }
}
