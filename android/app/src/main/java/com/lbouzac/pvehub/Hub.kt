package com.lbouzac.pvehub

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.SnapshotStateList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONException

// Portage de ios/Sources/PVEHub/Hub.swift (les alertes : Push.kt)

enum class Tab { Server, Guests, Apps, Exec, Chat }

/** Écrans poussés dans la pile d'un onglet */
sealed interface Route {
    data class Guest(val id: String) : Route
    data object Maint : Route
    data class Journal(val filter: String) : Route
    data object Sched : Route
    data object Store : Route
    data object Chats : Route
}

data class TextSheet(val title: String, val text: String)

/** État partagé de l'app (l'équivalent de l'objet S de la version web). À n'utiliser que sur le fil principal. */
object Hub {
    /** Actions de l'utilisateur : elles vont au bout même si l'écran change */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    fun go(block: suspend CoroutineScope.() -> Unit): Job = scope.launch(block = block)

    var loggedIn by mutableStateOf(false)
    var starting by mutableStateOf(true)
    var ov by mutableStateOf<J?>(null)
    var ai by mutableStateOf<J?>(null) // /api/assistant : fournisseurs, choix par défaut (clés jamais renvoyées)
    var online by mutableStateOf(true)
    var sched by mutableStateOf<List<J>?>(null)
    var ver by mutableStateOf<J?>(null)
    val toasts = mutableStateListOf<Toast>()
    var tab by mutableStateOf(Tab.Server)
    var taskTick by mutableIntStateOf(0) // une tâche Proxmox vient de finir : les fiches se rechargent
    var showSettings by mutableStateOf(false)
    var textSheet by mutableStateOf<TextSheet?>(null)
    val paths: Map<Tab, SnapshotStateList<Route>> = Tab.entries.associateWith { mutableStateListOf() }
    val path: SnapshotStateList<Route> get() = paths.getValue(tab)

    // onglet Commandes : cible ({"type":"host"} ou machine) et commande préremplie
    var execTarget by mutableStateOf("")
    var execCommand by mutableStateOf("")

    // maintenance (résumé sur l'écran Serveur)
    var mB by mutableStateOf<J?>(null)
    var mU by mutableStateOf<J?>(null)
    var mD by mutableStateOf<J?>(null)
    val mJobs = mutableStateMapOf<String, J>()
    private var mDAt = 0L

    // apps : dernier résultat gardé sur l'appareil, l'onglet s'affiche tout de suite puis se met à jour
    var apps by mutableStateOf(saved("apps")?.arr)
    var appsFull by mutableStateOf(false)
    var appsScan by mutableStateOf(apps != null)
    var appsErr by mutableStateOf<String?>(null)
    var appsAt = 0L
    private var appsAsk = 0

    // store
    val storeJobs = mutableStateMapOf<String, Map<String, Any?>>().apply {
        saved("storeJobs")?.dict?.forEach { (k, v) -> put(k, J(v).dict) }
    }
    var storeOpts: List<J>? = null

    val chat = ChatModel()

    val guests: List<J> get() = ov?.get("guests")?.arr.orEmpty()
    val nodes: List<J> get() = ov?.get("nodes")?.arr.orEmpty()
    val hermes: Boolean get() = ov?.get("hermes")?.bool ?: false
    val exec: Boolean get() = ov?.get("exec")?.bool ?: false
    fun guest(id: String): J? = guests.firstOrNull { it.id == id }
    fun guestByVmid(vmid: String): J? = guests.firstOrNull { it["vmid"].str == vmid }

    init { API.onUnauthorized = { loggedIn = false } }

    private fun saved(key: String): J? = prefs.getString(key, null)?.let { try { J.parse(it) } catch (_: JSONException) { null } }
    private fun save(key: String, json: Any) = prefs.edit().putString(key, json.toString()).apply()

    // ---- démarrage et rafraîchissement
    suspend fun start() {
        starting = true
        try {
            if (API.server.isEmpty()) return
            ov = API.get("/api/overview")
            loggedIn = true
            go { afterLogin() }
        } catch (_: Unauthorized) {
        } catch (_: APIError) {
            online = false
            loggedIn = Session.get() != null
        } finally {
            starting = false
        }
    }

    suspend fun afterLogin() = coroutineScope {
        launch { loadSched() }
        launch { checkVersion() }
        launch { loadMaint() }
        launch { chat.initChats() }
        Unit
    }

    suspend fun refresh() {
        try {
            ov = API.get("/api/overview")
            online = true
            if (ai == null) loadAi()
            if (!hermes && tab == Tab.Chat) tab = Tab.Server
        } catch (_: Unauthorized) {
        } catch (_: APIError) {
            online = false
        }
    }

    suspend fun logout() {
        Push.disable() // avant la déconnexion : le serveur ne l'accepte que connecté
        tryGet { API.post("/api/logout") }
        Session.set(null)
        prefs.edit().remove("apps").remove("lxcGrants").apply()
        chat.reset()
        ov = null
        ai = null
        apps = null
        appsAt = 0
        loggedIn = false
        showSettings = false
        tab = Tab.Server
        paths.values.forEach { it.clear() }
    }

    // ---- toasts
    private var toastId = 0L
    fun toast(text: String, seconds: Double = 3.5): Long {
        val t = Toast(++toastId, text)
        toasts += t
        go { delay((seconds * 1000).toLong()); dismissToast(t.id) }
        return t.id
    }
    fun dismissToast(id: Long) { toasts.removeAll { it.id == id } }
    fun fail(e: Exception, seconds: Double = 5.0) { toast("❌ ${e.message}", seconds) }

    // ---- actions sur les machines (boutons et Hermes)
    class Act(val label: String, val path: String, val danger: Boolean = false, val warn: String? = null)
    val ACT = mapOf(
        "start" to Act("Démarrer", "/api/power"),
        "shutdown" to Act("Éteindre", "/api/power"),
        "reboot" to Act("Redémarrer", "/api/power"),
        "stop" to Act("Forcer l'arrêt de", "/api/power", true, "Équivaut à débrancher la prise : risque de perte de données."),
        "snapshot" to Act("Snapshot de", "/api/snapshot"),
        "rollback" to Act("Revenir au snapshot", "/api/snapshot/rollback", true, "L'état actuel de la machine sera perdu."),
        "snapdelete" to Act("Supprimer le snapshot", "/api/snapshot/delete", true),
        "backup" to Act("Sauvegarder", "/api/backup"),
        "restore" to Act("Restaurer la sauvegarde sur", "/api/restore", true, "La machine sera écrasée. Elle doit être arrêtée."),
    )
    /** Actions que l'on peut pré-autoriser pour Hermes (jamais les destructrices) */
    val AUTO_OK = listOf(
        "start" to "Démarrer une machine", "shutdown" to "Éteindre une machine", "reboot" to "Redémarrer une machine",
        "snapshot" to "Créer un snapshot", "backup" to "Lancer une sauvegarde",
    )

    fun describe(a: Map<String, Any?>): String {
        val action = a["action"] as? String ?: "?"
        val vmid = J(a["vmid"]).str
        val g = guestByVmid(vmid)
        val type = a["type"] as? String ?: g?.get("type")?.str.orEmpty()
        val name = g?.get("name")?.str.orEmpty().let { if (it.isEmpty()) "" else " « $it »" }
        val extra = (a["name"] as? String)?.let { if (action == "snapshot") " « $it »" else " ($it)" }.orEmpty()
        return "${ACT[action]?.label ?: action} ${kind(type)} $vmid$name$extra"
    }

    /** Lance une action ; null si annulée, sinon « OK » ou le message d'erreur. */
    suspend fun runAction(a0: Map<String, Any?>, skipConfirm: Boolean = false): String? {
        val action = a0["action"] as? String ?: ""
        val d = ACT[action] ?: run { toast("Action inconnue : $action"); return null }
        val g = guestByVmid(J(a0["vmid"]).str)
        val a = a0 + mapOf("node" to (a0["node"] ?: g?.get("node")?.str), "type" to (a0["type"] ?: g?.get("type")?.str))
        if (J(a["node"]).str.isEmpty() || J(a["type"]).str.isEmpty()) {
            toast("Machine introuvable : ${J(a["vmid"]).str}")
            return null
        }
        val text = describe(a)
        if (!skipConfirm && !Dialog.confirm("$text ?", d.warn, if (d.danger) "Confirmer" else d.label.removeSuffix(" de"), d.danger)) return null
        return try {
            track(API.post(d.path, a), text)
        } catch (e: APIError) {
            fail(e)
            e.message
        }
    }

    /** Suit une tâche Proxmox jusqu'à la fin ; renvoie « OK » ou le message d'erreur. */
    suspend fun track(res: J, label: String): String {
        val t = toast("⏳ $label…", 2400.0)
        try {
            repeat(900) { i ->
                delay(if (i < 5) 1000 else 2500)
                val s = API.get("/api/task", mapOf("node" to res["node"].str, "upid" to res["upid"].str))
                if (s["status"].str == "stopped") {
                    val exit = s["exitstatus"].str
                    toast(if (exit == "OK") "✅ $label" else "❌ $label : $exit", 5.0)
                    refresh()
                    taskTick++
                    return exit
                }
            }
            return "toujours en cours"
        } catch (e: APIError) {
            fail(e)
            return e.message.orEmpty()
        } finally {
            dismissToast(t)
        }
    }

    // ---- horaires
    suspend fun loadSched() { tryGet { API.get("/api/schedules") }?.let { sched = it["items"].arr } }
    suspend fun saveSched(body: Map<String, Any?>): Boolean = try {
        sched = API.post("/api/schedules", body)["items"].arr
        true
    } catch (e: APIError) {
        fail(e)
        false
    }
    fun tName(t: J): String = guests.firstOrNull { sameGuest(it, t) }?.get("name")?.str ?: "${kind(t["type"].str)} ${t["vmid"].str}"
    fun sameGuest(a: J, b: J) = a["vmid"].str == b["vmid"].str && a["type"].str == b["type"].str

    // ---- maintenance
    suspend fun loadMaint(refresh: Boolean = false) = coroutineScope {
        val b = async { tryGet { API.get("/api/maint/backups") } }
        val u = async { tryGet { API.get("/api/maint/updates", if (refresh) mapOf("refresh" to "1") else emptyMap()) } }
        // SMART : pas plus d'une fois toutes les 5 min
        val now = System.currentTimeMillis()
        val rd = mD?.takeIf { !refresh && it["error"].isNil && now - mDAt < 300_000 }
            ?: tryGet { API.get("/api/disks") }?.also { mDAt = now }
        mB = b.await() ?: J(mapOf("error" to "Sauvegardes indisponibles"))
        mU = u.await() ?: J(mapOf("error" to "Mises à jour indisponibles"))
        mD = rd ?: J(mapOf("error" to "Disques indisponibles"))
        for (v in mU!!["jobs"].dict.values) { // mises à jour lancées depuis un autre appareil
            val j = J(v)
            val k = j["vmid"].str
            if ((mJobs[k]?.get("at")?.num ?: 0.0) <= j["at"].num) mJobs[k] = j
        }
    }

    class DiskState(val failed: Boolean, val hot: Boolean, val worn: Boolean) { val bad get() = failed || hot || worn }
    fun diskState(d: J): DiskState {
        val lim = mD?.get("limits")?.let { it[d["type"].str].opt ?: it["other"].opt } ?: 70.0
        return DiskState(
            failed = d["health"].str !in listOf("PASSED", "OK", "UNKNOWN", ""),
            hot = d["temp"].opt?.let { it >= lim } ?: false,
            worn = d["wearout"].opt?.let { it >= 90 } ?: false,
        )
    }
    fun bkState(g: J): String = when {
        g["last"].isNil -> "none"
        System.currentTimeMillis() / 1000.0 - g["last"]["ctime"].num > 7 * 86400 -> "old"
        else -> "ok"
    }
    fun updating(vmid: String): Boolean = mJobs[vmid]?.get("status")?.str in listOf("start", "snapshot", "upgrade")
    val ctsToUpdate: List<J> get() = mU?.get("cts")?.arr.orEmpty().filter { it["packages"].arr.isNotEmpty() }

    private const val UP_TO_DATE = "Tout est à jour ✓"
    private val maintParts: List<String>
        get() {
            val b = mB
            val late = b?.get("guests")?.arr.orEmpty().count { bkState(it) != "ok" }
            val upd = ctsToUpdate.size + if (mU?.get("host")?.get("packages")?.arr.isNullOrEmpty()) 0 else 1
            val bad = mD?.get("disks")?.arr.orEmpty().count { diskState(it).bad }
            return listOfNotNull(
                "aucune sauvegarde planifiée".takeIf { b != null && b["error"].isNil && b["jobs"].arr.isEmpty() },
                "${plural(late, "machine")} sans sauvegarde récente".takeIf { late > 0 },
                "sauvegarde en échec".takeIf { !b?.get("failed")?.arr.isNullOrEmpty() },
                "${plural(upd, "machine")} à mettre à jour".takeIf { upd > 0 },
                "${plural(bad, "disque")} à surveiller".takeIf { bad > 0 },
            )
        }
    val maintSummary: String
        get() = when {
            mB == null && mU == null -> "Sauvegardes et mises à jour"
            else -> (maintParts + listOfNotNull("recherche des mises à jour…".takeIf { mU?.get("scanning")?.bool == true && ctsToUpdate.isEmpty() }))
                .joinToString(" · ").capitalizedFirst().ifEmpty { UP_TO_DATE }
        }
    val maintAlert: Boolean get() = maintParts.isNotEmpty()

    // ---- apps
    suspend fun loadApps(rescan: Boolean = false) {
        appsAt = System.currentTimeMillis()
        val ask = ++appsAsk // un rechargement plus récent l'emporte
        if (!rescan && apps.isNullOrEmpty()) tryGet { API.get("/api/apps", mapOf("mine" to "1")) }?.let { r ->
            if (ask != appsAsk) return
            apps = r["apps"].arr; appsScan = r["scan"].bool; appsErr = null // d'abord tes apps (rapide), puis les suggestions
        }
        appsFull = false
        try {
            val r = API.get("/api/apps", if (rescan) mapOf("rescan" to "1") else emptyMap())
            if (ask != appsAsk) return
            apps = r["apps"].arr; appsScan = r["scan"].bool; appsErr = null; appsFull = true
            save("apps", r["apps"].v ?: JSONArray())
        } catch (e: APIError) {
            if (ask == appsAsk) appsErr = e.message
        }
    }

    /** Appliqué tout de suite à l'écran ; le serveur confirme ensuite */
    suspend fun saveApp(body: Map<String, Any?>) {
        val id = body["id"] as? String
        val list = apps.orEmpty()
        apps = when (body["op"]) {
            "edit" -> list.map { a ->
                if (a.id != id) a else J(
                    a.dict + listOf("added", "name", "url", "icon", "hidden").filter { k -> k in body && (k == "added" || J(body[k]).bool) }
                        .associateWith { k -> body[k] }
                )
            }
            "delete" -> list.filter { it.id != id }
            "add" -> list + J(mapOf("id" to "new:${System.nanoTime()}", "name" to body["name"], "url" to body["url"], "custom" to true, "added" to true))
            else -> list
        }
        try { API.post("/api/apps/save", body) } catch (e: APIError) { fail(e) }
        loadApps()
    }

    // ---- store
    fun addJob(j: Map<String, Any?>) {
        storeJobs[j["id"] as? String ?: return] = j
        saveJobs()
    }
    fun saveJobs() = save("storeJobs", jsonOf(storeJobs.toSortedMap().entries.toList().takeLast(10).associate { it.key to it.value }))

    // ---- version de PVE Hub
    suspend fun checkVersion(force: Boolean = false) {
        tryGet { API.get("/api/version", if (force) mapOf("check" to "1") else emptyMap()) }?.let { ver = it }
    }

    suspend fun doUpdate() {
        if (!Dialog.confirm(
                "Mettre à jour PVE Hub ?",
                "Le serveur télécharge la nouvelle version depuis GitHub puis redémarre (environ 1 minute).", "Mettre à jour",
            )) return
        var t = toast("⏳ Mise à jour en cours…", 600.0)
        try {
            val r = API.post("/api/update")
            dismissToast(t)
            t = toast("🔄 Redémarrage du serveur…", 600.0)
            repeat(45) { // attend que la nouvelle version réponde
                delay(2000)
                val v = tryGet { API.get("/api/version") }
                if (v != null && v["local"].str == r["version"].str) {
                    ver = v
                    toast("✅ PVE Hub ${v["local"].str} installé")
                    refresh()
                    return
                }
            }
            toast("Le serveur ne répond pas encore : réessaie dans un moment.", 8.0)
        } catch (e: APIError) {
            fail(e, 8.0)
        } finally {
            dismissToast(t)
        }
    }

    // ---- navigation entre onglets
    fun push(r: Route) { if (path.lastOrNull() != r) path += r } // un double toucher n'ouvre qu'un écran
    fun pop() { path.removeLastOrNull() }
    private fun show(t: Tab, r: Route) {
        tab = t
        path.clear()
        path += r
    }
    fun open(r: Route) = show(Tab.Server, r)

    /** Liens du Journal (même format que les notifications : maint, g=lxc/101, journal=login…) */
    fun openLink(h: String) {
        showSettings = false // une notification peut arriver feuille ouverte
        textSheet = null
        val arg = h.substringAfter("=", "")
        when (h.substringBefore("=")) {
            "maint" -> open(Route.Maint)
            "report" -> go { chat.openLatestReport() }
            "security" -> showSettings = true
            "apps" -> tab = Tab.Apps
            "sched" -> open(Route.Sched)
            "chat" -> if (arg.isEmpty()) tab = Tab.Chat else go { chat.openConv(arg) }
            "journal" -> open(Route.Journal(arg))
            "g" -> if (guest(arg) != null) show(Tab.Guests, Route.Guest(arg))
        }
    }
    fun runInExec(target: String? = null, command: String = "") {
        target?.let { execTarget = it }
        execCommand = command
        tab = Tab.Exec
    }
}

/** Texte brut dans une feuille (liste de paquets, rapport…) */
fun showText(title: String, text: String) { Hub.textSheet = TextSheet(title, text) }
