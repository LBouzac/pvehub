package com.lbouzac.pvehub

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import java.time.ZoneId

// Portage de ios/Sources/PVEHub/SchedView.swift
// Horaires d'allumage / d'extinction, exécutés par le serveur PVE Hub à l'heure du téléphone

val SCHED_DAYS = listOf("all" to "tous les jours", "week" to "du lundi au vendredi", "weekend" to "le week-end")
val SCHED_ACT = mapOf("start" to "Allumer", "shutdown" to "Éteindre")
private fun schedDays(k: String) = SCHED_DAYS.firstOrNull { it.first == k }?.second ?: k
private fun schedTitle(x: J) = "${SCHED_ACT[x["action"].str].orEmpty()} à ${x["time"].str}"

/** [item] null : nouvel horaire ; [preset] : machines déjà cochées (depuis une fiche machine) */
class SchedEdit(val item: J?, val preset: List<J> = emptyList())

@Composable
private fun EnabledSwitch(x: J) = Switch(
    x["enabled"].bool, { Hub.go { Hub.saveSched(mapOf("op" to "toggle", "id" to x.id)) } },
    Modifier.semantics { contentDescription = "Actif : ${schedTitle(x)}" },
)

/** Écran « Horaires » : tous les horaires */
@Composable
fun SchedView() {
    var editing by remember { mutableStateOf<SchedEdit?>(null) }
    LaunchedEffect(Unit) { Hub.loadSched() }

    Screen("Horaires", onRefresh = { Hub.loadSched() }) {
        item {
            Group(footer = "Touche un horaire pour le modifier. Exécutés par le serveur PVE Hub à ton heure, même app fermée ; chaque action est notée dans le Journal. « Éteindre » fait un arrêt propre.") {
                val all = Hub.sched
                if (all == null) LoadingRow()
                all.orEmpty().sortedBy { it["time"].str }.forEach { x ->
                    val start = x["action"].str == "start"
                    LinkRow(
                        if (start) Icons.Default.PlayArrow else Icons.Default.PowerSettingsNew, if (start) Green else Orange,
                        "${schedTitle(x)}, ${schedDays(x["days"].str)}", x["targets"].arr.joinToString(", ") { Hub.tName(it) },
                        onClick = {
                            Hub.go {
                                when (Dialog.actions(schedTitle(x), schedDays(x["days"].str), listOf("Modifier" to false, "Supprimer l'horaire" to true))) {
                                    0 -> editing = SchedEdit(x)
                                    1 -> Hub.saveSched(mapOf("op" to "delete", "id" to x.id))
                                }
                            }
                        },
                    ) { EnabledSwitch(x) }
                }
                LinkRow(Icons.Default.Add, accentColor, "Nouvel horaire", onClick = { editing = SchedEdit(null) })
            }
        }
    }
    editing?.let { SchedEditor(it) { editing = null } }
}

/** Éditeur : action, heure, jours et machines (plusieurs à la fois) */
@Composable
fun SchedEditor(edit: SchedEdit, onDismiss: () -> Unit) {
    val it0 = edit.item
    fun key(g: J) = "${g["type"].str}/${g["vmid"].str}"
    var action by remember { mutableStateOf(it0?.get("action")?.str ?: "shutdown") }
    var time by remember { mutableStateOf(it0?.get("time")?.str ?: "23:00") }
    var days by remember { mutableStateOf(it0?.get("days")?.str.orEmpty().ifEmpty { "all" }) }
    var sel by remember { mutableStateOf((it0?.get("targets")?.arr ?: edit.preset).map(::key).toSet()) }
    var busy by remember { mutableStateOf(false) }
    val guests = Hub.guests.filter { !it["template"].bool }.sortedBy { it["vmid"].int }

    suspend fun save() {
        val targets = guests.filter { key(it) in sel }.map(::guestRef)
        if (targets.isEmpty()) { Hub.toast("Choisis au moins une machine"); return }
        busy = true
        val body = mapOf(
            "op" to if (it0 == null) "add" else "update", "action" to action, "time" to time, "days" to days,
            "targets" to targets, "tz" to ZoneId.systemDefault().id,
        ) + if (it0 == null) emptyMap() else mapOf("id" to it0.id)
        if (Hub.saveSched(body)) onDismiss()
        busy = false
    }

    FullSheet(if (it0 == null) "Nouvel horaire" else "Horaire", onDismiss, action = "OK", enabled = !busy, onAction = { Hub.go { save() } }) {
        Segmented(SCHED_ACT.toList(), action) { action = it }
        Group {
            TimeLine(time) { time = it }
            PickLine("Jours", SCHED_DAYS.map { it.first to it.second.capitalizedFirst() }, days) { days = it }
        }
        Group(
            "Machines (${sel.size})",
            "Les machines sont traitées dans l'ordre de la liste. Pour décaler une machine (dix minutes après les autres, par exemple), crée un second horaire.",
        ) {
            guests.forEach { g ->
                val k = key(g)
                SwitchLine(k in sel, onChange = { on -> sel = if (on) sel + k else sel - k }) { GuestLabel(g) }
            }
        }
    }
}

/** Fiche d'une machine : ses horaires (seuls ou partagés avec d'autres machines) */
@Composable
fun GuestSchedSheet(g: J, onDismiss: () -> Unit) {
    var editing by remember { mutableStateOf<SchedEdit?>(null) }
    val mine = Hub.sched.orEmpty().filter { s -> s["targets"].arr.any { Hub.sameGuest(it, g) } }
    FullSheet("Horaires", onDismiss, cancel = null, action = "OK") {
        Group(
            guestTitle(g),
            "À ton heure, même app fermée : c'est le serveur PVE Hub qui s'en charge. La corbeille retire cette machine de l'horaire ; un horaire partagé se modifie dans « Tous les horaires ».",
        ) {
            mine.forEach { x ->
                Line {
                    Column(Modifier.weight(1f)) {
                        Text(schedTitle(x))
                        val others = x["targets"].arr.size - 1
                        Sub(schedDays(x["days"].str) + if (others > 0) " · avec ${plural(others, "autre")} machine${if (others > 1) "s" else ""}" else "")
                    }
                    IconButton({ Hub.go { Hub.saveSched(mapOf("op" to "remove_target", "id" to x.id, "type" to g["type"].str, "vmid" to g["vmid"].int)) } }) {
                        Icon(Icons.Default.Delete, "Retirer cette machine de l'horaire", tint = Red)
                    }
                    EnabledSwitch(x)
                }
            }
            LinkRow(Icons.Default.Add, accentColor, "Ajouter un horaire", onClick = { editing = SchedEdit(null, listOf(g)) })
            ButtonLine("Tous les horaires") { onDismiss(); Hub.open(Route.Sched) }
        }
    }
    editing?.let { SchedEditor(it) { editing = null } }
}
