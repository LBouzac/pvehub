package com.lbouzac.pvehub

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.TimeZone
import kotlinx.coroutines.launch

// Portage de ios/Sources/PVEHub/SettingsView.swift

@Composable
fun SettingsView() {
    fun close() { Hub.showSettings = false }
    FullSheet("Réglages", ::close, cancel = null, action = "OK") {
        Appearance()
        Notifications(::close)
        AssistantSection()
        Remote()
        Update()
        Security(::close)
        Group("Compte") {
            InfoLine("Serveur", API.server)
            ButtonLine("Se déconnecter", Red) { close(); Hub.go { Hub.logout() } }
        }
    }
}

@Composable
private fun TwoLines(title: String, sub: String?) = Column {
    Text(title)
    sub?.let { Sub(it) }
}

// ---- apparence
@Composable
private fun Appearance() = Group("Apparence", "Auto suit le réglage de ton téléphone. Couleur : ${ACCENTS.firstOrNull { it.first == accent }?.second.orEmpty()}.") {
    Line { Segmented(listOf("auto" to "Auto", "light" to "Clair", "dark" to "Sombre"), mode) { mode = it } }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(8.dp, 4.dp)) {
        ACCENTS.forEach { (k, label) ->
            val on = accent == k
            Box(
                Modifier.weight(1f).height(48.dp).selectable(on, role = Role.RadioButton) { accent = k }.semantics { contentDescription = label },
                Alignment.Center,
            ) {
                Box(
                    Modifier.size(32.dp).border(2.dp, if (on) MaterialTheme.colorScheme.onSurface else Color.Transparent, CircleShape)
                        .padding(4.dp).clip(CircleShape).background(accentTint(k, dark)),
                )
            }
        }
    }
}

// ---- notifications (alertes calculées par le serveur)
@Composable
private fun Notifications(close: () -> Unit) {
    val activity = LocalActivity.current as? MainActivity
    var push by remember { mutableStateOf<J?>(null) }
    var failed by remember { mutableStateOf<String?>(null) }
    // relus en revenant de ntfy ou des réglages d'Android
    var installed by remember { mutableStateOf(Push.distributorInstalled) }
    var allowed by remember { mutableStateOf(Push.allowed) }
    WhileVisible(Push.endpoint) {
        installed = Push.distributorInstalled
        allowed = Push.allowed
        try { push = API.get("/api/push"); failed = null } catch (e: APIError) { failed = e.message }
    }
    val s = push?.get("settings") ?: J(null)

    suspend fun post(body: Map<String, Any?>) {
        val r = API.post("/api/alerts", body)
        push = J(push?.dict.orEmpty() + ("settings" to r["settings"].v))
    }
    /** qBittorrent : adresse de son interface web (Outils → Options → Interface web), identifiant et mot de passe */
    suspend fun qbConfig() {
        val v = Dialog.form(
            "qBittorrent", "L'adresse de son interface web, et ses identifiants s'il en demande.",
            listOf(
                Dialog.Field("http://192.168.1.30:8080", s["qb_url"].str, keyboard = KeyboardType.Uri),
                Dialog.Field("Identifiant (facultatif)", s["qb_user"].str),
                Dialog.Field(if (s["qb_pass_set"].bool) "Mot de passe (inchangé)" else "Mot de passe", secure = true),
            ),
        ) ?: return
        val t = Hub.toast("⏳ Connexion à qBittorrent…", 20.0)
        try {
            post(mapOf("qb_url" to withScheme(v[0].trim()), "qb_user" to v[1], "qb_pass" to v[2]))
            Hub.toast("✅ qBittorrent connecté")
        } catch (e: APIError) {
            Hub.fail(e, 7.0)
        } finally {
            Hub.dismissToast(t)
        }
    }
    /** Le fuseau du téléphone accompagne chaque réglage : le conteneur, lui, est à l'heure UTC */
    fun set(k: String, v: Any) {
        Hub.go {
            try { post(mapOf(k to v, "tz" to TimeZone.getDefault().id)) } catch (e: APIError) { return@go Hub.fail(e) }
            if (k == "dl" && v == true && s["qb_url"].str.isEmpty()) qbConfig()
        }
    }

    val p = push
    if (p == null) return Group("Notifications") { LoadingRow(failed?.let { "⚠️ $it" } ?: "Chargement…") }
    if (!p["available"].bool) return Group("Notifications") {
        Line { TwoLines("Mise à jour nécessaire", "Le module de notifications n'est pas installé. Relance la mise à jour de PVE Hub.") }
    }
    val n = p["devices"].int
    Group(
        "Notifications",
        (if (n > 0) "${plural(n, "appareil")} abonné${if (n > 1) "s" else ""}. " else "Aucun appareil abonné pour l'instant. ") +
            "Les alertes sont vérifiées chaque minute par le serveur, même quand l'app est fermée.",
    ) {
        when {
            !installed -> {
                Line { TwoLines("Installe l'app ntfy", "Gratuite, elle transmet les alertes à ce téléphone. Elles sont chiffrées : ntfy ne peut pas les lire. Ouvre-la une fois, puis reviens ici.") }
                ButtonLine("Installer ntfy") { openUrl("https://play.google.com/store/apps/details?id=io.heckel.ntfy") }
            }
            !allowed && Push.refused -> {
                Line { TwoLines("Notifications refusées", "Autorise-les pour PVE Hub dans les réglages d'Android.") }
                ButtonLine("Ouvrir les réglages d'Android") {
                    activity?.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName))
                }
            }
            allowed && Push.endpoint.isNotEmpty() && Push.error == null -> Line {
                Icon(Icons.Default.CheckCircle, null, tint = Green)
                Text("Activées sur ce téléphone")
            }
            else -> ButtonLine("Activer les notifications sur ce téléphone") { activity?.let(Push::enable) }
        }
        Push.error?.let { Line { Sub("⚠️ $it") } }
        ButtonLine("Envoyer une notification de test") {
            Hub.go {
                try { Hub.toast("🔔 Envoyée à ${plural(API.post("/api/push/test")["sent"].int, "appareil")}") } catch (e: APIError) { Hub.fail(e, 6.0) }
            }
        }
    }

    @Composable
    fun Alert(k: String, label: String, sub: String? = null) = SwitchLine(s[k].bool, onChange = { set(k, it) }) { TwoLines(label, sub) }
    Group("Alertes") {
        Alert("stopped", "Machine arrêtée", "Sans qu'aucun arrêt n'ait été demandé")
        Alert("apps", "App hors ligne", "Une app de l'onglet Apps ne répond plus")
        Alert("smart", "Santé des disques", "Panne SMART, usure ou température")
        Alert("disk", "Disque ou stockage plein")
        if (s["disk"].bool) PickLine("Seuil", listOf(80, 85, 90, 95).map { "$it" to "$it %" }, s["disk_threshold"].str) { set("disk_threshold", it.toInt()) }
        Alert("backup", "Sauvegardes", "Échec, ou machine non sauvegardée depuis 7 jours")
        Alert("updates", "Résumé des mises à jour", "Une fois par semaine")
        Alert("dl", "Téléchargements", "Film ou série lancé, puis terminé (qBittorrent)")
        if (s["dl"].bool) Line({ Hub.go { qbConfig() } }) {
            Box(Modifier.weight(1f)) {
                TwoLines("qBittorrent", s["qb_url"].str.ifEmpty { "À configurer" } + s["qb_user"].str.let { if (it.isEmpty()) "" else " · $it" })
            }
            Chevron()
        }
        Alert("report", "Rapport du matin", if (Hub.hermes) "L'assistant résume l'état du serveur chaque jour" else "Résumé de l'état du serveur chaque jour")
        if (s["report"].bool) TimeLine(s["report_time"].str, "Heure du rapport") { set("report_time", it) }
        ButtonLine("Recevoir le rapport maintenant") { close(); Hub.go { Hub.chat.reportNow() } }
    }
}

// ---- accès à distance
@Composable
private fun Remote() {
    var remote by remember { mutableStateOf<J?>(null) }
    LaunchedEffect(Unit) { remote = tryGet { API.get("/api/remote") } ?: J(null) }
    val r = remote ?: return Group("Accès à distance") { LoadingRow() }
    val url = r["url"].str
    val running = r["installed"].bool && r["state"].str == "Running" && url.isNotEmpty()
    val repo = r["repo"].str.ifEmpty { "LBouzac/pvehub" }
    val cmd = "bash <(curl -fsSL https://raw.githubusercontent.com/$repo/main/pvehub-install.sh) tailscale ${r["ctid"].str.ifEmpty { "<ID>" }}"
    Group(
        "Accès à distance",
        if (running) "Depuis l'extérieur : l'app Tailscale doit être connectée sur ton téléphone, avec le même compte."
        else "Pour ouvrir l'app hors de chez toi, en HTTPS, lance cette commande dans le Shell de Proxmox.",
    ) {
        if (running) {
            InfoLine("Adresse", url.removePrefix("https://"))
            ButtonLine("Copier l'adresse") { copyText(url) }
        } else {
            Line {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(if (r["installed"].bool) "Tailscale installé mais pas connecté (${r["state"].str.ifEmpty { "?" }})" else "Non configuré")
                    SelectionContainer { Text(cmd, color = secondary, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
            ButtonLine("Copier la commande") { copyText(cmd) }
        }
    }
}

// ---- mise à jour du serveur PVE Hub
@Composable
private fun Update() {
    var checking by remember { mutableStateOf(false) }
    val v = Hub.ver
    val can = v?.get("can_update")?.bool == true
    Group(
        "Mise à jour",
        (v?.get("checked_at")?.opt?.let { "Dernière vérification : ${whenTs(it)}. " } ?: "") + "Vérification automatique une fois par semaine." +
            if (v != null && !can) "\n" + v["why_not"].str else "",
    ) {
        InfoLine("Version", v?.get("local")?.str.orEmpty().ifEmpty { "inconnue" })
        if (v?.get("available")?.bool == true) ButtonLine("Installer la nouvelle version", enabled = can) { Hub.go { Hub.doUpdate() } }
        else ButtonLine(
            when {
                checking -> "Vérification…"
                v == null -> "Vérifier maintenant"
                else -> v["error"].str.ifEmpty { "À jour · Vérifier maintenant" }
            },
            enabled = !checking,
        ) { Hub.go { checking = true; Hub.checkVersion(force = true); checking = false } }
    }
}

// ---- sécurité
@Composable
private fun Security(close: () -> Unit) {
    var auth by remember { mutableStateOf<J?>(null) }
    suspend fun load() { tryGet { API.get("/api/auth") }?.let { auth = it } }
    LaunchedEffect(Unit) { load() }
    val a = auth ?: return Group("Sécurité") { LoadingRow() }
    val enabled = a["enabled"].bool
    fun who(x: J) = x["who"].str.ifEmpty { x["ip"].str }

    suspend fun session(x: J) {
        val me = x["current"].bool
        if (!Dialog.confirm(
                uaName(x["ua"].str), "${who(x)} · connecté le ${whenTs(x["t"].num)}", if (me) "Me déconnecter" else "Déconnecter cet appareil", danger = true,
            )) return
        if (me) return Hub.logout()
        try { API.post("/api/auth/revoke", mapOf("id" to x.id)) } catch (e: APIError) { return Hub.fail(e) }
        Hub.toast("✅ Appareil déconnecté")
        load()
    }
    suspend fun others() {
        if (!Dialog.confirm("Déconnecter les autres appareils", "Tous les appareils devront se reconnecter, sauf celui-ci.", "Déconnecter", danger = true)) return
        try { API.post("/api/auth/revoke") } catch (e: APIError) { return Hub.fail(e) }
        Hub.toast("✅ Autres appareils déconnectés")
        load()
    }
    suspend fun password() {
        val v = Dialog.form(
            if (enabled) "Changer le mot de passe" else "Définir un mot de passe", "Au moins 10 caractères. Les autres appareils seront déconnectés.",
            listOfNotNull(
                Dialog.Field("Mot de passe actuel", secure = true).takeIf { enabled },
                Dialog.Field("Nouveau mot de passe", secure = true), Dialog.Field("Confirmer", secure = true),
            ),
        ) ?: return
        val (new, again) = v.takeLast(2)
        if (new != again) { Hub.toast("❌ Les deux mots de passe ne correspondent pas"); return }
        try { API.post("/api/auth/password", mapOf("current" to if (enabled) v[0] else "", "new" to new)) } catch (e: APIError) { return Hub.fail(e) }
        Hub.toast("✅ Mot de passe changé")
        load()
    }

    if (enabled) Group("Appareils connectés", "Touche un appareil pour le déconnecter.") {
        val l = a["sessions"].arr
        l.forEach { x ->
            Line({ Hub.go { session(x) } }) {
                TwoLines(uaName(x["ua"].str) + if (x["current"].bool) " · cet appareil" else "", "${who(x)} · actif ${ago(x["seen"].num)}")
            }
        }
        if (l.size > 1) ButtonLine("Déconnecter les autres appareils", Red) { Hub.go { others() } }
    }
    Group(
        if (enabled) null else "Sécurité",
        "Changer le mot de passe déconnecte aussi les autres appareils. Une notification arrive en cas de mot de passe incorrect.",
    ) {
        ButtonLine("Tentatives de connexion") { close(); Hub.open(Route.Journal("login")) }
        ButtonLine(if (enabled) "Changer le mot de passe" else "Définir un mot de passe") { Hub.go { password() } }
    }
}
