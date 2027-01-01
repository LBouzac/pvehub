package com.lbouzac.pvehub

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

// Logique sans interface, portage de ios/Sources/PVEHub/Logic.swift (testée par LogicTest.kt)

// ---- JSON dynamique
// L'API de PVE Hub renvoie tel quel ce que donne Proxmox (nombres parfois en texte, champs absents) :
// un accès souple évite des dizaines de modèles fragiles. Aucune lecture ne lève d'exception.
class J(raw: Any?) {
    val v: Any? = raw.takeIf { it != JSONObject.NULL }

    operator fun get(k: String): J = J(
        when (v) {
            is JSONObject -> v.opt(k)
            is Map<*, *> -> v[k]
            else -> null
        }
    )

    val str: String
        get() = when (v) {
            is String -> v
            is Boolean -> if (v) "1" else "0"
            is Number -> plain(v)
            else -> ""
        }
    val opt: Double?
        get() = when (v) {
            is Number -> v.toDouble()
            is Boolean -> if (v) 1.0 else 0.0
            // Kotlin accepterait « 12d » ou « NaN » comme nombres
            is String -> v.takeIf { s -> s.none { it.isLetter() && it != 'e' && it != 'E' } }?.toDoubleOrNull()
            else -> null
        }
    val num: Double get() = opt ?: 0.0
    val int: Int get() = num.toInt()
    val bool: Boolean
        get() = when (v) {
            null -> false
            is Boolean -> v
            is Number -> v.toDouble() != 0.0
            is String -> v.isNotEmpty() && v != "0"
            else -> true
        }
    val arr: List<J>
        get() = when (v) {
            is JSONArray -> List(v.length()) { J(v.opt(it)) }
            is List<*> -> v.map { J(it) }
            else -> emptyList()
        }
    val strs: List<String> get() = arr.map { it.str }
    val dict: Map<String, Any?>
        get() = when (v) {
            is JSONObject -> v.keys().asSequence().associateWith { J(v.opt(it)).v }
            is Map<*, *> -> v.entries.associate { it.key.toString() to J(it.value).v }
            else -> emptyMap()
        }
    val isNil: Boolean get() = v == null
    val id: String
        get() = listOf("id", "volid", "upid", "vmid", "name", "dev", "i").map { this[it].str }.firstOrNull { it.isNotEmpty() }
            ?: (this["ts"].str + this["title"].str)

    companion object {
        /** Lève JSONException si ce n'est ni un objet ni une liste : org.json prendrait une page HTML pour un texte. */
        fun parse(text: String): J = J(
            JSONTokener(text).nextValue().also { if (it !is JSONObject && it !is JSONArray) throw JSONException("Réponse non JSON") }
        )

        // 101.0 → « 101 », 0.0001 → « 0.0001 » (jamais « 1.0E-4 »)
        private fun plain(n: Number): String {
            val d = n.toDouble()
            if (!d.isFinite()) return n.toString()
            return if (d == 0.0) "0" else BigDecimal(n.toString()).stripTrailingZeros().toPlainString()
        }
    }
}

/** Corps de requête : une valeur null part comme `null` (JSONObject.put l'effacerait). */
fun jsonOf(m: Map<String, Any?>): JSONObject = JSONObject().apply { m.forEach { (k, v) -> put(k, jsonValue(v)) } }

private fun jsonValue(v: Any?): Any = when (v) {
    null -> JSONObject.NULL
    is J -> jsonValue(v.v)
    is Map<*, *> -> jsonOf(v.entries.associate { it.key.toString() to it.value })
    is Iterable<*> -> JSONArray().apply { v.forEach { put(jsonValue(it)) } }
    else -> v
}

// ---- Formats
// arrondi de la valeur binaire exacte, au pair : celui de String(format:) sur iPhone
private fun fixed(v: Double, digits: Int): String =
    if (v.isFinite()) BigDecimal(v).setScale(digits, RoundingMode.HALF_EVEN).toPlainString() else v.toString()

fun fb(n: Double): String {
    var x = n
    val u = listOf("o", "Ko", "Mo", "Go", "To")
    var i = 0
    while (x >= 1024 && i < 4) { x /= 1024; i++ }
    return fixed(x, if (i < 2) 0 else 1).replace(".", ",") + " " + u[i]
}
fun pct(a: Double, b: Double): Double = if (b > 0) minOf(100.0, a / b * 100) else 0.0
fun up(seconds: Double): String {
    val s = seconds.toLong()
    val d = s / 86400
    val h = s % 86400 / 3600
    return if (d > 0) "$d j $h h" else "$h h ${s % 3600 / 60} min"
}
fun kind(t: String): String = if (t == "qemu") "VM" else "CT"
fun p0(v: Double): String = fixed(v, 0)
val STATUS = mapOf("running" to "En marche", "stopped" to "Arrêtée", "paused" to "En pause", "online" to "En ligne", "offline" to "Hors ligne")

private fun fmt(pattern: String) = DateTimeFormatter.ofPattern(pattern, Locale.FRENCH)
private val fWhen = fmt("d MMM 'à' HH:mm")
private val fDay = fmt("EEEE d MMMM")
private val fHM = fmt("HH:mm")
private val fFull = fmt("EEEE d MMMM 'à' HH:mm")
private fun date(ts: Double): ZonedDateTime = Instant.ofEpochMilli((ts * 1000).toLong()).atZone(ZoneId.systemDefault())
fun whenTs(ts: Double): String = fWhen.format(date(ts))
fun hm(ts: Double): String = fHM.format(date(ts))
fun fullWhen(ts: Double): String = fFull.format(date(ts))
fun ago(ts: Double): String {
    val s = System.currentTimeMillis() / 1000.0 - ts
    return when {
        s < 3600 -> "il y a ${maxOf(1, (s / 60).roundToLong())} min"
        s < 86400 -> "il y a ${(s / 3600).roundToLong()} h"
        else -> "il y a ${(s / 86400).roundToLong()} j"
    }
}
fun dayLabel(ts: Double): String {
    val d = date(ts)
    val today = LocalDate.now()
    return when (d.toLocalDate()) {
        today -> "Aujourd'hui"
        today.minusDays(1) -> "Hier"
        else -> fDay.format(d).capitalizedFirst()
    }
}

/** « 23:00 » ↔ (heure, minute), pour les sélecteurs d'heure */
fun hmParts(s: String): Pair<Int, Int> {
    val p = s.split(":").map { it.toIntOrNull() ?: 0 }
    return (p[0].takeIf { it in 0..23 } ?: 0) to (p.getOrNull(1)?.takeIf { it in 0..59 } ?: 0)
}
fun hmString(h: Int, m: Int): String = "%02d:%02d".format(Locale.ROOT, h, m)
fun plural(n: Int, word: String): String = "$n $word${if (n > 1) "s" else ""}"
fun withScheme(u: String): String = if (Regex("^https?://", RegexOption.IGNORE_CASE).containsMatchIn(u)) u else "http://$u"
fun String.capitalizedFirst(): String = take(1).uppercase(Locale.FRENCH) + drop(1)

// ---- Plannings
private fun digits(s: String) = s.isNotEmpty() && s.all { it in '0'..'9' }
private fun words(s: String, sep: String = " ") = s.split(sep).filter { it.isNotEmpty() }
private fun listFr(n: List<String>) = if (n.size > 1) n.dropLast(1).joinToString(", ") + " et " + n.last() else n.joinToString("")

// Planification cron → français ; null si trop exotique (on affiche alors l'expression brute)
val DAYS = listOf("dimanche", "lundi", "mardi", "mercredi", "jeudi", "vendredi", "samedi", "dimanche")
val DAYN = mapOf("sun" to 0, "mon" to 1, "tue" to 2, "wed" to 3, "thu" to 4, "fri" to 5, "sat" to 6)
private val CRON_SPECIAL = mapOf(
    "@reboot" to "Au démarrage", "@hourly" to "Toutes les heures", "@daily" to "Tous les jours à 00:00",
    "@midnight" to "Tous les jours à 00:00", "@weekly" to "Le dimanche à 00:00", "@monthly" to "Le 1er du mois à 00:00",
    "@yearly" to "Le 1er janvier à 00:00", "@annually" to "Le 1er janvier à 00:00",
)
fun cronFr(s: String): String? {
    CRON_SPECIAL[s.lowercase(Locale.ROOT)]?.let { return it }
    val p = words(s)
    if (p.size != 5) return null
    val (mi, h, dom, mon, dow) = p
    fun every(x: String) = x.removePrefix("*/").takeIf { x.startsWith("*/") && digits(it) }
    fun day(x: String) = (if (digits(x)) x.toIntOrNull() else DAYN[x.lowercase(Locale.ROOT)])?.let { DAYS.getOrNull(it) }
    if (mon != "*") return null
    if (dom == "*" && dow == "*") {
        if (h == "*") {
            if (mi == "*") return "Chaque minute"
            every(mi)?.let { return "Toutes les $it minutes" }
            if (digits(mi)) return "Toutes les heures à :${mi.padStart(2, '0')}"
        }
        if (digits(mi)) every(h)?.let { return "Toutes les $it heures à :${mi.padStart(2, '0')}" }
    }
    if (!digits(mi) || !digits(h)) return null
    val t = "${h.padStart(2, '0')}:${mi.padStart(2, '0')}"
    if (dom == "*" && dow == "*") return "Tous les jours à $t"
    if (dom == "*") {
        val r = words(dow, "-")
        if (r.size == 2) {
            val a = day(r[0])
            val b = day(r[1])
            if (a != null && b != null) return "Du $a au $b à $t"
        }
        val ds = words(dow, ",").map { day(it) ?: return null }
        return "Le ${listFr(ds)} à $t"
    }
    if (digits(dom) && dow == "*") return "Le ${if (dom == "1") "1er" else dom} de chaque mois à $t"
    return null
}

private val DOW_PVE = DAYN.mapValues { DAYS[it.value] }
private val HOUR_RE = Regex("([0-9]{1,2}):([0-9]{2})")

/** Format calendrier de Proxmox : « 01:00 », « sun 02:00 », « mon..fri 21:00 »… */
fun scheduleFr(s0: String): String {
    val s = s0.trim()
    val parts = words(s)
    val t = parts.lastOrNull()?.let { HOUR_RE.matchEntire(it) }?.let { it.groupValues[1].padStart(2, '0') + ":" + it.groupValues[2] }
    if (t != null && parts.size == 1) return "Tous les jours à $t"
    if (t != null && parts.size == 2) {
        val r = parts[0].split("..").map { DOW_PVE[it] }
        if (r.size == 2 && null !in r) return "Du ${r[0]} au ${r[1]} à $t"
        val ds = words(parts[0], ",").map { DOW_PVE[it] }
        if (null !in ds) return "Le ${listFr(ds.filterNotNull())} à $t"
    }
    return s.ifEmpty { "Planification inconnue" }
}
fun bkWho(j: J): String {
    val exclude = j["exclude"].str.replace(",", ", ")
    return if (j["all"].bool) "Toutes les machines" + (if (exclude.isEmpty()) "" else " sauf $exclude")
    else "Machines " + j["vmid"].str.replace(",", ", ")
}

/** Planification Proxmox → (heure, jours), ou null si elle ne rentre pas dans les préréglages */
fun bkParse(sc: String): Pair<String, String>? {
    val p = words(sc.trim())
    if (p.size !in 1..2) return null
    val (h, m) = HOUR_RE.matchEntire(p.last())?.destructured ?: return null
    val days = if (p.size == 1) "all" else mapOf("mon..fri" to "week", "sat,sun" to "weekend", "sun" to "sun")[p[0]] ?: return null
    return "${h.padStart(2, '0')}:$m" to days
}

fun uaName(u: String): String =
    listOf("iPhone" to "iPhone", "iPad" to "iPad", "Android" to "Android", "Mac OS" to "Mac", "Windows" to "Windows", "Linux" to "Linux")
        .firstOrNull { it.first in u }?.second ?: "Appareil inconnu"

// ---- Hermes
val ACTION_RE = Regex("```pvehub\\n?([\\s\\S]*?)```")
private val LXC_RE = Regex("""printf\s+'approve %s ([^'\\]+?)\\n'\s+"\$\(date \+%s\)"\s*>\s*/root/\.lxc-approve""")
fun matches(re: Regex, s: String): List<String> = re.findAll(s).map { it.groupValues[1].trim() }.toList()
fun lxcGrants(content: String): List<String> = matches(LXC_RE, content).distinct()

/** Découpe une réponse de Hermes : (langue, contenu), langue null pour le texte ; un bloc pas encore fermé va jusqu'à la fin */
fun splitMessage(text: String): List<Pair<String?, String>> {
    val out = mutableListOf<Pair<String?, String>>()
    var rest = text
    while (true) {
        val open = rest.indexOf("```")
        if (open < 0) break
        out += null to rest.substring(0, open)
        val after = rest.substring(open + 3)
        // comme la version web : la langue est collée aux ```, puis un saut de ligne facultatif
        val lang = after.takeWhile { it.isLetterOrDigit() || it == '_' || it == '-' }
        val body = after.substring(lang.length).removePrefix("\n")
        val close = body.indexOf("```")
        out += lang.lowercase(Locale.ROOT) to if (close < 0) body else body.substring(0, close)
        rest = if (close < 0) "" else body.substring(close + 3) // sans fermeture : réponse en cours
    }
    out += null to rest
    return out.filter { it.first != null || it.second.isNotBlank() }
}

// ---- Markdown simple des réponses : titres, listes, gras, italique, code, liens http(s)
data class Span(val text: String, val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false, val link: String? = null)

private val MD_TITLE = Regex("(?m)^#{1,4} (.+)$")
private val MD_ITEM = Regex("(?m)^[-*] ")
private val MD_INLINE = Regex(
    """`([^`\n]+)`|\*\*(?!\s)(.+?\*?)\*\*|\*(?![\s*])([^*\n]*[^\s*])\*|(?<![\p{L}\p{N}_])_(?![\s_])([^_\n]*[^\s_])_(?![\p{L}\p{N}_])|\[([^\]\n]+)\]\((https?://[^)\s]+)\)"""
)

fun markdown(s: String): List<Span> = inline(s.trim('\n').replace(MD_TITLE, "**$1**").replace(MD_ITEM, "• "), Span(""))

private fun inline(s: String, style: Span): List<Span> = buildList {
    var at = 0
    for (m in MD_INLINE.findAll(s)) {
        if (m.range.first > at) add(style.copy(text = s.substring(at, m.range.first)))
        val (code, bold, star, under, label) = m.destructured
        when {
            code.isNotEmpty() -> add(style.copy(text = code, code = true))
            bold.isNotEmpty() -> addAll(inline(bold, style.copy(bold = true)))
            label.isNotEmpty() -> add(style.copy(text = label, link = m.groupValues[6]))
            else -> addAll(inline(star + under, style.copy(italic = true)))
        }
        at = m.range.last + 1
    }
    if (at < s.length) add(style.copy(text = s.substring(at)))
}

fun dayFull(ts: Double): String = fDay.format(date(ts))
