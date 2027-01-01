package com.lbouzac.pvehub

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// Portage de ios/Sources/PVEHub/GuestsView.swift

fun guestIcon(type: String): ImageVector = if (type == "qemu") Icons.Default.DesktopWindows else Icons.Default.Inventory2
fun guestColor(type: String): Color = if (type == "qemu") Indigo else Teal
fun guestTitle(g: J): String = g["name"].str.ifEmpty { g["vmid"].str }
private fun orUnnamed(g: J): String = g["name"].str.ifEmpty { "sans nom" }
/** Ce qui désigne une machine dans les requêtes */
fun guestRef(g: J): Map<String, Any?> = mapOf("node" to g["node"].str, "type" to g["type"].str, "vmid" to g["vmid"].int)
private fun guestQuery(g: J): Map<String, String> = mapOf("node" to g["node"].str, "type" to g["type"].str, "vmid" to g["vmid"].str)
fun execTargetJSON(g: J): String = jsonOf(guestRef(g)).toString()

// ---- Liste des machines
@Composable
fun GuestsView() {
    var q by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("all") }
    val s = q.trim().lowercase()
    val list = Hub.guests
        .filter { (filter == "all" || it["status"].str == filter) && (s.isEmpty() || s in it["vmid"].str || s in it["name"].str.lowercase()) }
        .sortedWith(compareBy({ it["status"].str != "running" }, { it["vmid"].int }))

    Screen("Machines", live = true, onRefresh = { Hub.refresh() }) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                InputField(q, { q = it }, "Rechercher")
                Segmented(listOf("all" to "Toutes", "running" to "Actives", "stopped" to "Arrêtées"), filter) { filter = it }
            }
        }
        item {
            Group {
                if (list.isEmpty()) LoadingRow(if (Hub.ov == null) "Chargement…" else "Aucune machine")
                list.forEach { GuestRow(it) }
            }
        }
    }
}

@Composable
private fun GuestRow(g: J) = Line({ Hub.push(Route.Guest(g.id)) }) {
    val status = g["status"].str
    IconBox(guestIcon(g["type"].str), guestColor(g["type"].str))
    Column(Modifier.weight(1f)) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(orUnnamed(g), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (g["template"].bool) Pill("modèle")
        }
        val state = if (status == "running") "CPU ${p0(g["cpu"].num * 100)} % · RAM ${fb(g["mem"].num)}" else STATUS[status] ?: status
        Sub("${kind(g["type"].str)} ${g["vmid"].str} · $state", maxLines = 1)
    }
    StatusDot(status)
    Chevron()
}

/** Icône, nom et numéro d'une machine, dans une ligne à cocher */
@Composable
fun RowScope.GuestLabel(g: J) {
    IconBox(guestIcon(g["type"].str), guestColor(g["type"].str))
    Column {
        Text(guestTitle(g), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Sub("${kind(g["type"].str)} ${g["vmid"].str}")
    }
}

// ---- Fiche d'une machine
@Composable
fun GuestDetail(id: String) {
    val g = Hub.guest(id)
    if (g == null) Screen("Machine") { item { Group { LoadingRow(if (Hub.ov == null) "Chargement…" else "Machine introuvable") } } }
    else GuestContent(g)
}

@Composable
private fun GuestContent(g: J) {
    var rrd by remember { mutableStateOf(emptyList<J>()) }
    var cfg by remember { mutableStateOf<J?>(null) }
    var snaps by remember { mutableStateOf<List<J>?>(null) }
    var snapsErr by remember { mutableStateOf<String?>(null) }
    var bk by remember { mutableStateOf<J?>(null) }
    var bkErr by remember { mutableStateOf<String?>(null) }
    var onboot by remember { mutableStateOf<Boolean?>(null) }
    var showRes by remember { mutableStateOf(false) }
    var showSched by remember { mutableStateOf(false) }

    val query = guestQuery(g)
    suspend fun loadExtras() = coroutineScope {
        launch { tryGet { API.get("/api/guest", query) }?.let { cfg = it; onboot = null } }
        launch { Hub.loadSched() }
        launch { try { snaps = API.get("/api/snapshots", query)["items"].arr; snapsErr = null } catch (e: APIError) { snapsErr = e.message } }
        launch { try { bk = API.get("/api/backups", query); bkErr = null } catch (e: APIError) { bkErr = e.message } }
        Unit
    }
    WhileVisible(query, tf) {
        while (true) {
            tryGet { API.get("/api/rrd", query + ("tf" to tf)) }?.let { rrd = it["data"].arr }
            delay(60_000)
        }
    }
    LaunchedEffect(query, Hub.taskTick) { loadExtras() }

    fun act(action: String, vararg extra: Pair<String, Any?>, skipConfirm: Boolean = false) {
        Hub.go { Hub.runAction(guestRef(g) + ("action" to action) + extra, skipConfirm) }
    }

    val status = g["status"].str
    val on = status == "running"
    val type = g["type"].str
    Screen(orUnnamed(g), onRefresh = { Hub.refresh(); loadExtras() }) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.padding(horizontal = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    StatusDot(status)
                    Text("${kind(type)} ${g["vmid"].str} · ${STATUS[status] ?: status}" + if (on) " depuis ${up(g["uptime"].num)}" else "", color = secondary)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PowerButton("Démarrer", Icons.Default.PlayArrow, Green, !on) { act("start") }
                    PowerButton("Éteindre", Icons.Default.PowerSettingsNew, Orange, on) { act("shutdown") }
                    PowerButton("Redémarrer", Icons.Default.RestartAlt, Blue, on) { act("reboot") }
                    PowerButton("Forcer", Icons.Default.Stop, Red, on) { act("stop") }
                }
            }
        }
        if (Hub.hermes) item {
            Group { LinkRow(Icons.Default.ChatBubble, Indigo, "Demander à l'assistant", onClick = { askHermes(g) }) }
        }
        item {
            val cpu = g["cpu"].num * 100
            val disk = g["disk"].num
            Group("Ressources") {
                MeterRow("Processeur", "${if (on) p0(cpu) + " %" else "–"} · ${plural(g["maxcpu"].int, "cœur")}", if (on) cpu else 0.0, Icons.Default.Memory, Orange)
                MeterRow("Mémoire", "${if (on) fb(g["mem"].num) else "–"} / ${fb(g["maxmem"].num)}", if (on) pct(g["mem"].num, g["maxmem"].num) else 0.0, Icons.Default.DeveloperBoard, Blue)
                MeterRow("Disque", "${if (disk > 0) fb(disk) else "–"} / ${fb(g["maxdisk"].num)}", pct(disk, g["maxdisk"].num), Icons.Default.Storage, Purple)
                LinkRow(Icons.Default.SwapVert, Green, "Réseau") { Sub("↓ ${fb(g["netin"].num)} · ↑ ${fb(g["netout"].num)}") }
                ButtonLine("Modifier les ressources") { showRes = true }
            }
        }
        item {
            Group("Activité") {
                Line {
                    Column(Modifier.weight(1f), Arrangement.spacedBy(12.dp)) {
                        TimeframePicker()
                        UsageChart(rrd, listOf(cpuSeries, memSeries), maxY = 100.0)
                        UsageChart(rrd, netSeries) { fb(it) + "/s" }
                    }
                }
            }
        }
        item {
            Group("Options", "Après une coupure de courant ou un redémarrage du serveur, les machines cochées repartent toutes seules.") {
                SwitchLine(onboot ?: (cfg?.get("config")?.get("onboot")?.int == 1), enabled = cfg != null, onChange = { v ->
                    onboot = v
                    Hub.go {
                        try {
                            API.post("/api/guest/config", guestRef(g) + ("onboot" to v))
                            Hub.toast(if (v) "✅ Démarrera avec le serveur" else "Ne démarrera plus avec le serveur")
                        } catch (e: APIError) {
                            onboot = !v
                            Hub.fail(e)
                        }
                    }
                }) {
                    IconBox(Icons.Default.PowerSettingsNew, Green)
                    Text("Démarrer avec le serveur")
                }
                LinkRow(Icons.Default.Schedule, Indigo, "Horaires", schedSummary(g), chevron = true, onClick = { showSched = true })
                if (Hub.exec) LinkRow(Icons.Default.Terminal, Gray, "Lancer une commande", chevron = true, onClick = { Hub.runInExec(execTargetJSON(g)) })
            }
        }
        item {
            Group("Snapshots") {
                val list = snaps
                if (snapsErr != null) LoadingRow(snapsErr!!)
                else if (list == null) LoadingRow()
                else {
                    list.forEach { s ->
                        val name = s["name"].str
                        TwoLines(name, listOf(if (s["snaptime"].num > 0) whenTs(s["snaptime"].num) else "", s["description"].str.trim())) {
                            Hub.go {
                                when (Dialog.actions(name, null, listOf("Revenir à ce snapshot" to false, "Supprimer le snapshot" to true))) {
                                    0 -> act("rollback", "name" to name)
                                    1 -> act("snapdelete", "name" to name)
                                }
                            }
                        }
                    }
                    LinkRow(Icons.Default.PhotoCamera, Blue, "Créer un snapshot", onClick = {
                        Hub.go {
                            val name = "pvehub-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmm"))
                            Dialog.form("Nouveau snapshot", g["name"].str, listOf(Dialog.Field("Nom", name), Dialog.Field("Description (facultatif)")))?.let { v ->
                                act("snapshot", "name" to v[0].trim(), "description" to v[1], skipConfirm = true)
                            }
                        }
                    })
                }
            }
        }
        item {
            Group("Sauvegardes") {
                val b = bk
                if (bkErr != null) LoadingRow(bkErr!!)
                else if (b == null) LoadingRow()
                else {
                    b["items"].arr.take(15).forEach { x ->
                        val at = whenTs(x["ctime"].num)
                        TwoLines(at + if (x["protected"].bool) " 🔒" else "", listOf(x["storage"].str, fb(x["size"].num), x["notes"].str)) {
                            Hub.go {
                                if (Dialog.actions("Sauvegarde", at, listOf("Restaurer sur cette machine" to true)) == 0) act("restore", "volid" to x["volid"].str)
                            }
                        }
                    }
                    val stores = b["storages"].strs
                    if (stores.isEmpty()) LoadingRow("Aucun stockage de sauvegarde sur ce nœud")
                    else LinkRow(Icons.Default.SaveAlt, Green, "Sauvegarder maintenant", onClick = {
                        Hub.go {
                            val si = if (stores.size > 1) Dialog.actions("Stockage", null, stores.map { it to false }) else 0
                            if (si < 0) return@go
                            val mi = Dialog.actions("Mode", null, BK_MODE.map { it.second to false })
                            if (mi >= 0) act("backup", "storage" to stores[si], "mode" to BK_MODE[mi].first, skipConfirm = true)
                        }
                    })
                }
            }
        }
    }
    if (showRes) ResourcesSheet(g, cfg, { cfg = it }) { showRes = false }
    if (showSched) GuestSchedSheet(g) { showSched = false }
}

/** Ligne à toucher : titre, et détails non vides séparés par des points */
@Composable
private fun TwoLines(title: String, details: List<String>, onClick: () -> Unit) = Line(onClick) {
    Column(Modifier.weight(1f)) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        details.filter { it.isNotEmpty() }.joinToString(" · ").let { if (it.isNotEmpty()) Sub(it, maxLines = 1) }
    }
    Chevron()
}

private fun schedSummary(g: J): String {
    val l = (Hub.sched ?: return "Chargement…").filter { s -> s["targets"].arr.any { Hub.sameGuest(it, g) } }
    return l.joinToString(" · ") { "${if (it["enabled"].bool) "" else "⏸ "}${SCHED_ACT[it["action"].str].orEmpty()} à ${it["time"].str}" }
        .ifEmpty { "Allumer ou éteindre à heure fixe" }
}

private fun askHermes(g: J) {
    val status = g["status"].str
    val on = status == "running"
    val label = "${kind(g["type"].str)} ${g["vmid"].str} « ${orUnnamed(g)} »"
    val ctx = "État actuel vu par PVE Hub : $label sur le nœud ${g["node"].str}, ${(STATUS[status] ?: status).lowercase()}${if (on) " depuis " + up(g["uptime"].num) else ""}. " +
        "CPU ${if (on) p0(g["cpu"].num * 100) + " %" else "–"} sur ${g["maxcpu"].int} cœur(s), mémoire ${if (on) fb(g["mem"].num) else "–"} / ${fb(g["maxmem"].num)}, " +
        "disque ${if (g["disk"].num > 0) fb(g["disk"].num) else "–"} / ${fb(g["maxdisk"].num)}."
    Hub.chat.ask("Regarde la $label : est-ce que tout va bien ? Si quelque chose cloche, explique-moi pourquoi et propose une solution.", ctx)
}

@Composable
private fun RowScope.PowerButton(title: String, icon: ImageVector, color: Color, enabled: Boolean, onClick: () -> Unit) = Column(
    Modifier.weight(1f).alpha(if (enabled) 1f else 0.45f).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surface)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(vertical = 10.dp, horizontal = 2.dp),
    Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally,
) {
    Icon(icon, null, tint = if (enabled) color else secondary)
    Text(title, style = MaterialTheme.typography.labelSmall, maxLines = 1)
}

// ---- Ressources (cœurs, mémoire, disque)
private val SIZE_RE = Regex("size=([\\d.]+)([KMGT]?)")

@Composable
fun ResourcesSheet(g: J, cfg: J?, onSaved: (J) -> Unit, onDismiss: () -> Unit) {
    val c = cfg?.get("config") ?: J(null)
    // valeurs à l'ouverture : la fiche se rafraîchit derrière, la saisie ne bouge pas
    val origCores = remember { c["cores"].int.takeIf { it > 0 } ?: g["maxcpu"].int }
    val origMem = remember { ((c["memory"].opt ?: (g["maxmem"].num / 1_048_576)) / 1024 * 100).roundToInt() / 100.0 } // Go
    var cores by remember { mutableIntStateOf(origCores) }
    var memory by remember { mutableStateOf(J(origMem).str.replace(".", ",")) }
    var grow by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val disk = listOf("rootfs", "scsi0", "virtio0", "sata0", "ide0").map { c[it].str }.firstOrNull { it.isNotEmpty() }
        ?.let { SIZE_RE.find(it) }?.let { m -> "${m.groupValues[1]} ${m.groupValues[2].ifEmpty { "G" }}o" }

    suspend fun save() {
        val newMem = ((memory.replace(",", ".").trim().toDoubleOrNull() ?: 0.0) * 1024).roundToInt()
        val changes = buildMap<String, Any?> {
            if (cores != origCores) put("cores", cores)
            if (newMem > 0 && newMem != (origMem * 1024).roundToInt()) put("memory", newMem)
            if (grow > 0) put("disk_grow", grow)
        }
        if (changes.isEmpty()) { Hub.toast("Rien n'a changé"); return onDismiss() }
        if (grow > 0 && !Dialog.confirm("Agrandir le disque de $grow Go ?", "C'est définitif : Proxmox ne sait pas réduire un disque.", "Agrandir")) return
        busy = true
        val t = Hub.toast("⏳ Application…", 120.0)
        try {
            val r = API.post("/api/guest/config", guestRef(g) + changes)
            Hub.toast(if (r["restart_needed"].bool) "✅ Enregistré : appliqué au prochain redémarrage de la VM" else "✅ Ressources modifiées", 5.0)
            onDismiss()
            tryGet { API.get("/api/guest", guestQuery(g)) }?.let(onSaved)
            Hub.refresh()
        } catch (e: APIError) {
            Hub.fail(e, 6.0)
        } finally {
            Hub.dismissToast(t)
            busy = false
        }
    }

    FullSheet("Ressources", onDismiss, action = "OK", enabled = !busy, onAction = { Hub.go { save() } }) {
        Group(footer = "${kind(g["type"].str)} ${g["vmid"].str}") {
            StepLine("Cœurs : $cores", cores, 1..256) { cores = it }
            Line { InputField(memory, { memory = it }, "Mémoire (Go)", keyboard = KeyboardType.Decimal) }
        }
        Group(footer = (disk?.let { "Disque actuel : $it. " } ?: "") + "Proxmox ne sait pas réduire un disque.") {
            StepLine("Agrandir le disque de $grow Go", grow, 0..4096) { grow = it }
        }
    }
}
