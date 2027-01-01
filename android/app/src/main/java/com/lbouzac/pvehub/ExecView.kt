package com.lbouzac.pvehub

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import org.json.JSONException

// Portage de ios/Sources/PVEHub/ExecView.swift

private val PRESETS = listOf("uptime", "df -h", "free -h", "top -bn1 | head -15", "ip -br a", "systemctl --failed", "apt list --upgradable 2>/dev/null", "docker ps")
private val HOST = jsonOf(mapOf("type" to "host")).toString()

/** Hors de l'écran : une commande lancée va au bout et s'affiche même si on a changé d'onglet */
private object Exec {
    var busy by mutableStateOf(false)
    private var saved by Pref("exec", "[]")
    val log: List<J> get() = try { J.parse(saved).arr } catch (_: JSONException) { emptyList() }
    fun clear() { saved = "[]" }

    suspend fun run(target: String, label: String, command: String) {
        if (command.isEmpty() || busy) return
        busy = true
        val at = System.currentTimeMillis() / 1000.0
        val r = try {
            API.post("/api/exec", J.parse(target).dict + ("command" to command)).let { mapOf("code" to it["code"].int, "output" to it["output"].str, "ms" to it["ms"].opt) }
        } catch (_: NetworkError) {
            mapOf("code" to -1, "output" to "Connexion coupée avant la fin. Si la commande redémarre PVE Hub (mise à jour), c'est normal : rouvre l'app dans un moment.")
        } catch (e: APIError) {
            mapOf("code" to -1, "output" to e.message)
        } finally {
            busy = false
        }
        val entry = mapOf("command" to command, "label" to label, "at" to at) + r + ("output" to J(r["output"]).str.takeLast(8000))
        saved = jsonOf(mapOf("l" to (listOf(entry) + log.map { it.dict }).take(15))).getJSONArray("l").toString()
    }
}

/** Hôte puis machines allumées (comme la version web) */
private fun targets(): List<Pair<String, String>> = listOf(HOST to "Hôte ${Hub.nodes.firstOrNull()?.get("node")?.str.orEmpty()}") +
    Hub.guests.filter { it["status"].str == "running" && !it["template"].bool }.sortedBy { it["vmid"].int }
        .map { execTargetJSON(it) to "${kind(it["type"].str)} ${it["vmid"].str} · ${it["name"].str}" }

private fun run(target: String, command: String) {
    Hub.go { Exec.run(target, targets().firstOrNull { it.first == target }?.second ?: "Hôte", command.trim()) }
}

@Composable
fun ExecView() {
    var sec by rememberSaveable { mutableStateOf("run") }
    var cronTarget by rememberSaveable { mutableStateOf(HOST) }
    val targets = targets()
    // machine éteinte entre-temps, ou premier affichage ; attend la vue d'ensemble pour ne pas oublier la machine demandée
    LaunchedEffect(targets.map { it.first }, Hub.execTarget) {
        if (Hub.ov != null && targets.none { it.first == Hub.execTarget }) Hub.execTarget = HOST
        if (Hub.ov != null && targets.none { it.first == cronTarget }) cronTarget = HOST
    }
    LaunchedEffect(Hub.execCommand) { if (Hub.execCommand.isNotEmpty()) sec = "run" }

    if (!Hub.exec) return Screen("Commandes", settings = true) {
        item {
            Group {
                Line {
                    Column {
                        Text(if (Hub.ov == null) "Chargement…" else "Pas encore activé", fontWeight = FontWeight.Bold)
                        if (Hub.ov != null) Sub("Les commandes passent par une clé SSH vers l'hôte Proxmox. Relance l'installeur en mode mise à jour et réponds « o » à la question sur les commandes.")
                    }
                }
            }
        }
    }
    Screen("Commandes", settings = true) {
        item { Segmented(listOf("run" to "Exécuter", "cron" to "Tâches planifiées"), sec) { sec = it } }
        if (sec == "cron") item { CronSection(targets.filter { "\"qemu\"" !in it.first }, cronTarget, { cronTarget = it }) { cmd -> // crontab : hôte et conteneurs
            // exécution immédiate : on passe par Exécuter pour voir le résultat
            Hub.execTarget = cronTarget
            Hub.execCommand = cmd
            sec = "run"
            run(cronTarget, cmd)
        } } else {
            item {
                Group {
                    PickLine("Exécuter sur", targets, Hub.execTarget) { Hub.execTarget = it }
                    Line { InputField(Hub.execCommand, { Hub.execCommand = it }, "Commande", hint = "ex. df -h", mono = true, singleLine = false, minLines = 3) }
                    ButtonLine(if (Exec.busy) "Exécution…" else "Exécuter", enabled = !Exec.busy && Hub.execCommand.isNotBlank(), main = true) { run(Hub.execTarget, Hub.execCommand) }
                }
            }
            item {
                Group("Raccourcis", "Sur l'hôte, en root. Dans une VM, l'agent QEMU doit être installé. 60 s maximum par commande.") {
                    Line {
                        Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                            PRESETS.forEach { p ->
                                FilledTonalButton({ Hub.execCommand = p; run(Hub.execTarget, p) }, enabled = !Exec.busy) { Text(p, fontFamily = FontFamily.Monospace) }
                            }
                        }
                    }
                }
            }
            val log = Exec.log
            if (log.isNotEmpty()) item { Group("Résultats", action = "Effacer" to Exec::clear) { log.forEach { Result(it) } } }
        }
    }
}

@Composable
private fun Result(r: J) = Line {
    val ok = r["code"].int == 0
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$ ${r["command"].str}", Modifier.weight(1f), fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(if (ok) "OK" else "code ${r["code"].int}", color = if (ok) Green else Red, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
        val ms = r["ms"].opt?.let { " · %.1f s".format(Locale.FRENCH, it / 1000) }.orEmpty()
        Text("${r["label"].str} · ${hm(r["at"].num)}$ms", color = secondary, style = MaterialTheme.typography.bodySmall)
        SelectionContainer(Modifier.horizontalScroll(rememberScrollState())) {
            Text(r["output"].str.ifEmpty { "(aucune sortie)" }, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, softWrap = false)
        }
    }
}

// ---- Tâches planifiées (crontab)
/** [hash] : empreinte de la crontab affichée ; le serveur refuse si elle a changé entre-temps */
class CronEdit(val job: J?, val hash: String)

private suspend fun cronSave(body: Map<String, Any?>, target: String, hash: String): J? = try {
    API.post("/api/cron", J.parse(target).dict + ("hash" to hash) + body)
} catch (e: APIError) {
    Hub.fail(e, 6.0)
    null
}

@Composable
private fun CronSection(targets: List<Pair<String, String>>, target: String, onTarget: (String) -> Unit, onRun: (String) -> Unit) {
    var cron by remember(target) { mutableStateOf<J?>(null) }
    var err by remember(target) { mutableStateOf<String?>(null) }
    var editing by remember(target) { mutableStateOf<CronEdit?>(null) }
    suspend fun load() {
        cron = null
        err = null
        try { cron = API.get("/api/cron", J.parse(target).dict.mapValues { J(it.value).str }) } catch (e: APIError) { err = e.message }
    }
    LaunchedEffect(target) { load() }

    suspend fun menu(job: J, hash: String) {
        val sched = job["sched"].str
        val cmd = job["cmd"].str
        val toggle = if (job["enabled"].bool) "Désactiver" else "Activer"
        when (Dialog.actions(cronFr(sched) ?: sched, cmd, listOf("Lancer maintenant" to false, "Modifier" to false, toggle to false, "Supprimer" to true))) {
            0 -> onRun(cmd)
            1 -> editing = CronEdit(job, hash)
            2 -> cronSave(mapOf("op" to "toggle", "i" to job["i"].int), target, hash)?.let { cron = it }
            3 -> if (Dialog.confirm("Supprimer cette tâche ?", cmd, "Supprimer", danger = true))
                cronSave(mapOf("op" to "delete", "i" to job["i"].int), target, hash)?.let { cron = it }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group { PickLine("Machine", targets, target, onTarget) }
        Group(
            "Tâches", "Crontab de root. Les tâches système (/etc/cron.d) et les sauvegardes planifiées de Proxmox ne sont pas listées ici.",
            action = "Actualiser" to { Hub.go { load() } },
        ) {
            val c = cron
            if (err != null) LoadingRow(err!!)
            else if (c == null) LoadingRow()
            else if (!c["available"].bool) Line {
                Column {
                    Text("cron n'est pas installé")
                    Sub("Sur Alpine : apk add cronie. Sur Debian : apt install cron.")
                }
            } else {
                val hash = c["hash"].str
                c["entries"].arr.forEach { job ->
                    val fr = cronFr(job["sched"].str)
                    val on = job["enabled"].bool
                    Line({ Hub.go { menu(job, hash) } }) {
                        Column(Modifier.weight(1f).alpha(if (on) 1f else 0.45f)) {
                            Text(fr ?: job["sched"].str)
                            Text(
                                (if (fr != null) job["sched"].str + " · " else "") + job["cmd"].str, color = secondary, fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (!on) Pill("désactivée")
                        Chevron()
                    }
                }
                LinkRow(Icons.Default.Add, accentColor, "Ajouter une tâche", onClick = { editing = CronEdit(null, hash) })
            }
        }
    }
    editing?.let { e -> CronEditor(e, target, { cron = it }) { editing = null } }
}

private val CRON_PRESETS = listOf(
    "5min" to "Toutes les 5 minutes", "hour" to "Toutes les heures", "day" to "Tous les jours", "week" to "Chaque semaine",
    "month" to "Chaque mois", "reboot" to "Au démarrage", "custom" to "Personnalisé",
)

/** Ce que les préréglages savent décrire ; [expr] null pour « custom » */
private data class When(val preset: String = "day", val time: String = "03:00", val dow: String = "1", val dom: String = "1") {
    val expr: String?
        get() {
            val (h, m) = hmParts(time)
            return when (preset) {
                "5min" -> "*/5 * * * *"
                "hour" -> "0 * * * *"
                "day" -> "$m $h * * *"
                "week" -> "$m $h * * $dow"
                "month" -> "$m $h $dom * *"
                "reboot" -> "@reboot"
                else -> null
            }
        }
}

/** Retrouve le préréglage qui correspond à une tâche existante */
private fun whenOf(sched: String): When {
    CRON_PRESETS.map { When(it.first) }.firstOrNull { it.preset in listOf("5min", "hour", "reboot") && it.expr == sched }?.let { return it }
    val p = sched.split(" ").filter { it.isNotEmpty() }
    val h = p.getOrNull(1)?.toIntOrNull()
    val m = p.getOrNull(0)?.toIntOrNull()
    if (p.size != 5 || h !in 0..23 || m !in 0..59 || p[3] != "*") return When("custom")
    val time = hmString(h!!, m!!)
    return when {
        p[2] == "*" && p[4] == "*" -> When("day", time)
        p[2] == "*" && p[4].toIntOrNull() in 0..6 -> When("week", time, dow = p[4])
        p[4] == "*" && p[2].toIntOrNull() in 1..28 -> When("month", time, dom = p[2])
        else -> When("custom", time)
    }
}

@Composable
fun CronEditor(edit: CronEdit, target: String, onSaved: (J) -> Unit, onDismiss: () -> Unit) {
    val job = edit.job
    var w by remember { mutableStateOf(if (job == null) When() else whenOf(job["sched"].str)) }
    var sched by remember { mutableStateOf(job?.get("sched")?.str ?: w.expr.orEmpty()) }
    var cmd by remember { mutableStateOf(job?.get("cmd")?.str.orEmpty()) }
    var busy by remember { mutableStateOf(false) }
    fun set(n: When) { w = n; n.expr?.let { sched = it } }

    suspend fun save() {
        busy = true
        val body = mapOf("op" to if (job == null) "add" else "edit", "sched" to sched.trim(), "cmd" to cmd.trim()) +
            if (job == null) emptyMap() else mapOf("i" to job["i"].int)
        cronSave(body, target, edit.hash)?.let { onSaved(it); onDismiss() }
        busy = false
    }

    FullSheet(if (job == null) "Nouvelle tâche" else "Modifier", onDismiss, action = "Enregistrer", enabled = !busy, onAction = { Hub.go { save() } }) {
        Group("Quand") {
            PickLine("Fréquence", CRON_PRESETS, w.preset) { set(w.copy(preset = it)) }
            if (w.preset in listOf("day", "week", "month")) TimeLine(w.time) { set(w.copy(time = it)) }
            if (w.preset == "week") PickLine("Jour", listOf(1, 2, 3, 4, 5, 6, 0).map { "$it" to DAYS[it].capitalizedFirst() }, w.dow) { set(w.copy(dow = it)) }
            if (w.preset == "month") PickLine("Jour du mois", (1..28).map { "$it" to "$it" }, w.dom) { set(w.copy(dom = it)) }
            Line { InputField(sched, { sched = it; if (it != w.expr) w = w.copy(preset = "custom") }, "Expression cron", hint = "0 3 * * *", mono = true) }
        }
        val v = sched.trim().replace(Regex("\\s+"), " ")
        Group(
            if (v.isEmpty()) "Commande" else cronFr(v) ?: "Expression personnalisée : $v",
            "Une seule ligne. Exécutée par root${if (target == HOST) " sur l'hôte Proxmox" else " dans le conteneur"}.",
        ) {
            Line { InputField(cmd, { cmd = it.replace("\n", " ") }, "Commande", hint = "/root/sauvegarde.sh", mono = true, singleLine = false) }
        }
    }
}
