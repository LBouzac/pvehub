package com.lbouzac.pvehub

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.DeveloperBoard
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// Portage de ios/Sources/PVEHub/ServerView.swift

// ---- Graphiques
class Series(val name: String, val color: Color, val value: (J) -> Double?)

val cpuSeries = Series("CPU", Orange) { r -> r["cpu"].opt?.let { it * 100 } }
val memSeries = Series("Mémoire", Blue) { r ->
    val m = r["mem"].opt ?: r["memused"].opt
    val t = r["maxmem"].opt ?: r["memtotal"].opt
    if (m == null || t == null || t <= 0) null else minOf(100.0, m / t * 100)
}
val netSeries = listOf(Series("Entrant", Green) { it["netin"].opt }, Series("Sortant", Orange) { it["netout"].opt })

/** Courbe et aire ; [maxY] null : l'échelle suit les valeurs */
@Composable
fun UsageChart(rows: List<J>, series: List<Series>, maxY: Double? = null, unit: (Double) -> String = { p0(it) + " %" }) {
    val lines = remember(rows, series) {
        series.map { s -> rows.mapNotNull { r -> s.value(r)?.takeIf { it.isFinite() }?.let { r["time"].num to it } }.sortedBy { it.first } }
    }
    val all = lines.flatten()
    val top = maxY ?: maxOf(1.0, (all.maxOfOrNull { it.second } ?: 1.0) * 1.15)
    val t0 = all.minOfOrNull { it.first } ?: 0.0
    val t1 = all.maxOfOrNull { it.first } ?: 0.0
    val grid = MaterialTheme.colorScheme.outlineVariant
    val small = MaterialTheme.typography.labelSmall
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            series.forEach { s ->
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(s.color, RoundedCornerShape(2.dp)))
                    Text(s.name, style = MaterialTheme.typography.labelMedium, color = secondary)
                }
            }
        }
        if (t1 <= t0) return@Column Box(Modifier.height(110.dp)) { Sub("Pas encore de données") }
        val spoken = series.zip(lines).mapNotNull { (s, l) -> l.lastOrNull()?.let { "${s.name} ${unit(it.second)}" } }.joinToString(", ")
        Row(Modifier.height(110.dp), Arrangement.spacedBy(6.dp)) {
            Canvas(Modifier.weight(1f).fillMaxHeight().padding(vertical = 7.dp).semantics { contentDescription = "Graphique. Dernières valeurs : $spoken" }) {
                for (i in 0..2) (size.height * i / 2).let { y -> drawLine(grid, Offset(0f, y), Offset(size.width, y)) }
                lines.forEachIndexed { i, pts ->
                    if (pts.size < 2) return@forEachIndexed
                    val xy = pts.map { (t, v) ->
                        Offset(((t - t0) / (t1 - t0)).toFloat() * size.width, (1 - (v / top).coerceIn(0.0, 1.0)).toFloat() * size.height)
                    }
                    val line = Path().apply { xy.forEachIndexed { k, o -> if (k == 0) moveTo(o.x, o.y) else lineTo(o.x, o.y) } }
                    val area = Path().apply { addPath(line); lineTo(xy.last().x, size.height); lineTo(xy.first().x, size.height); close() }
                    drawPath(area, series[i].color.copy(alpha = 0.12f))
                    drawPath(line, series[i].color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            Column(Modifier.fillMaxHeight(), Arrangement.SpaceBetween, Alignment.End) {
                listOf(top, top / 2, 0.0).forEach { Text(unit(it), style = small, color = secondary) }
            }
        }
        Row {
            Text(whenTs(t0), Modifier.weight(1f), style = small, color = secondary)
            Text(whenTs(t1), style = small, color = secondary)
        }
    }
}

var tf by Pref("tf", "hour")
val TFS = listOf("hour" to "1 h", "day" to "24 h", "week" to "7 j", "month" to "30 j")

@Composable
fun TimeframePicker() = Segmented(TFS, tf) { tf = it }

// ---- Serveur
@Composable
fun ServerView() {
    val nodeRrd = remember { mutableStateMapOf<String, List<J>>() }
    val nodes = Hub.nodes
    val real = Hub.guests.filter { !it["template"].bool }
    val storages = Hub.ov?.get("storage")?.arr.orEmpty().filter { it["status"].str == "available" && it["maxdisk"].num > 0 }

    suspend fun loadCharts() {
        for (n in Hub.nodes.map { it["node"].str }) {
            tryGet { API.get("/api/rrd", mapOf("node" to n, "tf" to tf)) }?.let { nodeRrd[n] = it["data"].arr }
        }
    }
    // graphiques : toutes les minutes, à chaque changement de période, et dès que les nœuds sont connus
    WhileVisible(tf, nodes.map { it["node"].str }) { while (true) { loadCharts(); delay(60_000) } }

    Screen("Serveur", live = true, onRefresh = { Hub.refresh(); loadCharts() }) {
        if (Hub.ver?.get("available")?.bool == true) item {
            val can = Hub.ver!!["can_update"].bool
            Group {
                LinkRow(
                    Icons.Default.Download, accentColor, "Mise à jour disponible",
                    if (can) "Touche pour installer la nouvelle version" else Hub.ver!!["why_not"].str,
                    onClick = { if (can) Hub.go { Hub.doUpdate() } else Hub.showSettings = true },
                )
            }
        }
        item { Tiles(nodes, real, storages) }
        item {
            Group {
                LinkRow(Icons.Default.Build, Orange, "Maintenance", Hub.maintSummary, chevron = true, onClick = { Hub.push(Route.Maint) }) {
                    if (Hub.maintAlert) Dot(Orange)
                }
                LinkRow(Icons.Default.Notifications, Red, "Journal", "Alertes, connexions et actions", chevron = true, onClick = { Hub.push(Route.Journal("")) })
                LinkRow(Icons.Default.PowerSettingsNew, Indigo, "Horaires", schedSubtitle(), chevron = true, onClick = { Hub.push(Route.Sched) })
            }
        }
        nodes.forEach { n -> item { NodeSection(n, nodeRrd[n["node"].str].orEmpty()) } }
        if (storages.isNotEmpty()) item {
            Group("Stockage") {
                storages.forEach { s ->
                    MeterRow(
                        s["storage"].str + if (nodes.size > 1) " · ${s["node"].str}" else "",
                        "${fb(s["disk"].num)} / ${fb(s["maxdisk"].num)}", pct(s["disk"].num, s["maxdisk"].num),
                    )
                }
            }
        }
        item {
            val act = real.filter { it["status"].str == "running" }.sortedByDescending { it["cpu"].num }.take(6)
            Group("Machines actives") {
                if (act.isEmpty()) LoadingRow(if (Hub.ov == null) "Chargement…" else "Aucune machine allumée")
                act.forEach { g ->
                    Line({ Hub.push(Route.Guest(g.id)) }) {
                        StatusDot("running")
                        Text(guestTitle(g), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Sub("${kind(g["type"].str)} ${g["vmid"].str} · CPU ${p0(g["cpu"].num * 100)} %")
                        Chevron()
                    }
                }
            }
        }
    }
}

private fun schedSubtitle(): String {
    val s = Hub.sched
    if (s.isNullOrEmpty()) return "Allumer ou éteindre des machines à heure fixe"
    val on = s.count { it["enabled"].bool }
    return "$on actif${if (on > 1) "s" else ""} sur ${s.size}"
}

@Composable
private fun NodeSection(n: J, rrd: List<J>) = Group("Nœud ${n["node"].str}") {
    val status = n["status"].str
    val c = n["cpu"].num * 100
    Line {
        StatusDot(status)
        Text(STATUS[status] ?: status, Modifier.weight(1f))
        if (status == "online") Sub("depuis ${up(n["uptime"].num)}")
    }
    MeterRow("Processeur", "${p0(c)} % · ${n["maxcpu"].int} cœurs", c)
    MeterRow("Mémoire", "${fb(n["mem"].num)} / ${fb(n["maxmem"].num)}", pct(n["mem"].num, n["maxmem"].num))
    MeterRow("Disque système", "${fb(n["disk"].num)} / ${fb(n["maxdisk"].num)}", pct(n["disk"].num, n["maxdisk"].num))
    Line {
        Column(Modifier.weight(1f), Arrangement.spacedBy(10.dp)) {
            TimeframePicker()
            UsageChart(rrd, listOf(cpuSeries, memSeries), maxY = 100.0)
        }
    }
}

@Composable
private fun Tiles(nodes: List<J>, real: List<J>, storages: List<J>) {
    fun cores(n: J) = maxOf(1.0, n["maxcpu"].num)
    val cpu = nodes.sumOf { it["cpu"].num * cores(it) } / maxOf(1.0, nodes.sumOf(::cores)) * 100
    val mem = pct(nodes.sumOf { it["mem"].num }, nodes.sumOf { it["maxmem"].num })
    val disk = if (storages.isEmpty()) null else pct(storages.sumOf { it["disk"].num }, storages.sumOf { it["maxdisk"].num })
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
            Tile(Icons.Default.PlayArrow, Green, "Actives", "${real.count { it["status"].str == "running" }}", " / ${real.size}", null) { Hub.tab = Tab.Guests }
            Tile(Icons.Default.Memory, Orange, "CPU", p0(cpu), " %", cpu)
        }
        Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) {
            Tile(Icons.Default.DeveloperBoard, Blue, "Mémoire", p0(mem), " %", mem)
            Tile(Icons.Default.Storage, Purple, "Stockage", disk?.let(::p0) ?: "–", " %", disk)
        }
    }
}

@Composable
private fun RowScope.Tile(icon: ImageVector, color: Color, title: String, value: String, unit: String, bar: Double?, onClick: (() -> Unit)? = null) = Column(
    Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface)
        .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(14.dp),
    Arrangement.spacedBy(6.dp),
) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = color)
        Text(title, style = MaterialTheme.typography.titleSmall, color = color)
    }
    val grey = secondary
    val big = MaterialTheme.typography.titleMedium.fontSize
    Text(
        buildAnnotatedString { append(value); withStyle(SpanStyle(grey, big)) { append(unit) } },
        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold,
    )
    bar?.let { UsageBar(it) }
}
