package com.lbouzac.pvehub

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

// Portage de ios/Sources/PVEHub/AssistantView.swift : fournisseurs (Hermes, Claude, format OpenAI) et modèle de chaque conversation

data class AiChoice(val provider: String, val model: String) {
    val json get() = mapOf("provider" to provider, "model" to model)

    companion object {
        fun of(j: J): AiChoice? = j["provider"].str.let { if (it.isEmpty()) null else AiChoice(it, j["model"].str) }
    }
}

/** Ordre d'affichage des préréglages (le serveur les envoie dans un objet JSON, sans ordre garanti) */
private val PRESET_ORDER = listOf("claude", "openai", "gemini", "deepseek", "mistral", "qwen", "openrouter", "ollama", "hermes", "custom")

val Hub.aiProviders: List<J> get() = ai?.get("providers")?.arr.orEmpty()
fun Hub.aiProvider(id: String?): J? = aiProviders.firstOrNull { it.id == id }
/** {provider, model} venu du serveur : null si absent ou si le fournisseur a été supprimé */
fun Hub.aiChoice(j: J): AiChoice? = AiChoice.of(j)?.takeIf { aiProvider(it.provider) != null }
fun Hub.aiLabel(c: AiChoice?): String {
    val p = aiProvider(c?.provider) ?: return "Choisir un assistant"
    return p["name"].str + if (c!!.model.isEmpty()) "" else " · ${c.model}"
}
suspend fun Hub.loadAi() { tryGet { API.get("/api/assistant") }?.let { ai = it } }
/** Demande la liste des modèles au fournisseur (sans le cache du serveur) : ça répond ou l'erreur exacte */
suspend fun Hub.testAi(id: String) {
    try {
        val n = API.get("/api/assistant/models", mapOf("id" to id, "fresh" to "1"))["models"].arr.size
        toast("✅ Ça répond" + if (n > 0) " (${plural(n, "modèle")})" else "")
    } catch (e: APIError) {
        toast("⚠️ ${e.message}", 8.0)
    }
}

/** Fournisseur puis modèle (liste du fournisseur, recherche, ou nom saisi). allowNone : « Sans IA » (rapport du matin). */
@Composable
fun AiPicker(current: AiChoice?, allowNone: Boolean = false, onPick: (AiChoice?) -> Unit, onDismiss: () -> Unit) {
    var provider by remember { mutableStateOf<J?>(null) }
    fun pick(c: AiChoice?) { onPick(c); onDismiss() }
    val p = provider
    if (p != null) return FullSheet(p["name"].str, { provider = null }, cancel = "Retour") { ModelList(p, current, ::pick) }
    FullSheet("Assistant", onDismiss) {
        Group {
            if (allowNone) Choice("Sans IA (rapport factuel)", current == null) { pick(null) }
            Hub.aiProviders.forEach { x ->
                // Hermes choisit son modèle lui-même
                Choice(x["name"].str, current?.provider == x.id, current?.model.orEmpty()) { if (x["type"].str == "hermes") pick(AiChoice(x.id, "")) else provider = x }
            }
            if (Hub.aiProviders.isEmpty()) LoadingRow("Aucun fournisseur : ajoute-en un dans Réglages → Assistant.")
        }
    }
}

@Composable
private fun Choice(title: String, on: Boolean, detail: String = "", onClick: () -> Unit) = Line(onClick) {
    Column(Modifier.weight(1f)) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (on && detail.isNotEmpty()) Sub(detail, maxLines = 1)
    }
    if (on) Icon(Icons.Default.Check, "Choisi", tint = accentColor)
}

@Composable
private fun ModelList(p: J, current: AiChoice?, onPick: (AiChoice) -> Unit) {
    var models by remember { mutableStateOf<List<String>?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try { models = API.get("/api/assistant/models", mapOf("id" to p.id))["models"].strs } catch (e: APIError) { err = e.message }
    }
    val typed = q.trim()
    val found = models.orEmpty().filter { it.contains(typed, ignoreCase = true) }
    InputField(q, { q = it }, "Rechercher ou saisir un modèle")
    Group(footer = if (found.size > 100) "${found.size} modèles : affine la recherche pour voir les autres." else null) {
        if (typed.isNotEmpty() && typed !in models.orEmpty()) ButtonLine("Utiliser « $typed »") { onPick(AiChoice(p.id, typed)) }
        if (err != null) LoadingRow("⚠️ $err. Tu peux saisir le nom du modèle.") else if (models == null) LoadingRow()
        found.take(100).forEach { m -> AiChoice(p.id, m).let { c -> Choice(m, c == current) { onPick(c) } } }
    }
}

/** Fiche d'un fournisseur : la clé n'est jamais réaffichée (seule sa fin), vide = garder l'actuelle */
@Composable
fun ProviderSheet(provider: J?, onDismiss: () -> Unit) {
    val presets = Hub.ai?.get("presets") ?: J(null)
    var preset by remember { mutableStateOf(provider?.get("preset")?.str ?: "claude") }
    var name by remember { mutableStateOf((provider ?: presets[preset])["name"].str) }
    var url by remember { mutableStateOf((provider ?: presets[preset])["url"].str) }
    var key by remember { mutableStateOf("") }
    var fallback by remember { mutableStateOf(provider?.get("fallback")?.let { it.isNil || it.bool } ?: true) }
    var busy by remember { mutableStateOf(false) }
    val pr = presets[preset]
    val oldKey = provider?.get("key")?.str.orEmpty()
    val claude = pr["type"].str == "anthropic"

    suspend fun save() {
        busy = true
        val body = mapOf(
            "preset" to preset, "name" to name.trim(), "url" to url.trim().let { if (it.isEmpty()) "" else withScheme(it) }, "key" to key.trim(), "fallback" to fallback,
        ) + if (provider == null) emptyMap() else mapOf("id" to provider.id)
        try {
            val r = API.post("/api/assistant/provider", body)
            Hub.ai = r
            onDismiss()
            Hub.go { Hub.testAi(r["id"].str) }
            Hub.refresh()
        } catch (e: APIError) {
            Hub.fail(e, 6.0)
        } finally {
            busy = false
        }
    }
    suspend fun delete(p: J) {
        if (!Dialog.confirm("Supprimer ${p["name"].str} ?", "Sa clé est effacée du serveur. Tes conversations sont gardées.", "Supprimer", danger = true)) return
        try {
            Hub.ai = API.post("/api/assistant/provider/delete", mapOf("id" to p.id))
            onDismiss()
            Hub.refresh()
        } catch (e: APIError) {
            Hub.fail(e)
        }
    }

    FullSheet(provider?.get("name")?.str ?: "Fournisseur", onDismiss, action = "OK", enabled = !busy, onAction = { Hub.go { save() } }) {
        Group(
            footer = (if (oldKey.isEmpty()) "La clé reste sur ton serveur PVE Hub et n'est jamais réaffichée."
            else "Laisse la clé vide pour garder l'actuelle. Si tu changes l'adresse, retape la clé.") +
                if (claude && Hub.ai?.get("claude")?.bool == false) "\n⚠️ Bibliothèque de Claude absente : relance la mise à jour de PVE Hub." else "",
        ) {
            if (provider != null) InfoLine("Type", pr["name"].str)
            else PickLine("Type", PRESET_ORDER.filter { !presets[it].isNil }.map { it to presets[it]["name"].str }, preset) {
                preset = it
                name = presets[it]["name"].str
                url = presets[it]["url"].str
            }
            Line { InputField(name, { name = it }, "Nom") }
            Line { InputField(url, { url = it }, "Adresse", hint = pr["hint"].str.ifEmpty { "https://…" }, keyboard = KeyboardType.Uri) }
            Line { InputField(key, { key = it }, if (oldKey.isEmpty()) "Clé" else "Clé ($oldKey)", hint = if (preset == "ollama") "facultative" else "colle ta clé", secure = true) }
            if (claude) SwitchLine(fallback, onChange = { fallback = it }) {
                Column {
                    Text("Secours si refus")
                    Sub("Anthropic relance sur un autre modèle Claude")
                }
            }
        }
        if (provider != null) Group {
            ButtonLine("Tester") { Hub.go { Hub.testAi(provider.id) } }
            ButtonLine("Supprimer", Red) { Hub.go { delete(provider) } }
        }
    }
}

private class Editing(val provider: J?)

/** Réglages → Assistant : interrupteur, fournisseurs (avec leur état), choix par défaut et rapport du matin */
@Composable
fun AssistantSection() {
    var editing by remember { mutableStateOf<Editing?>(null) }
    var picking by remember { mutableStateOf<String?>(null) } // « default » ou « report »
    val status = remember { mutableStateMapOf<String, String>() }
    val providers = Hub.aiProviders
    val ai = Hub.ai

    LaunchedEffect(Unit) { Hub.loadAi() }
    // état de chaque fournisseur : la liste de ses modèles (gardée 10 min par le serveur)
    LaunchedEffect(providers.map { it.dict }) {
        coroutineScope {
            providers.forEach { p ->
                launch {
                    status[p.id] = try {
                        val n = API.get("/api/assistant/models", mapOf("id" to p.id))["models"].arr.size
                        if (p["type"].str == "hermes") "✓ Joignable" else "✓ ${plural(n, "modèle")}"
                    } catch (e: APIError) {
                        "⚠️ ${e.message}"
                    }
                }
            }
        }
    }

    val privacy = (if (ai?.get("exec")?.bool == true) "L'assistant peut lancer des commandes pour enquêter : chacune attend ton accord."
    else "Section Commandes désactivée : l'assistant discute et propose, sans rien lancer.") +
        " Avec un fournisseur en ligne, la sortie des commandes que tu autorises part chez lui ; avec Ollama, rien ne sort de chez toi."
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Group("Assistant") {
            SwitchLine(Hub.hermes, enabled = providers.isNotEmpty(), onChange = { v -> Hub.go { setEnabled(v) } }) {
                Column {
                    Text("Assistant")
                    Sub(if (providers.isEmpty()) "Ajoute un fournisseur ci-dessous" else "Onglet, « Demander à l'assistant », rapport rédigé")
                }
            }
        }
        Group("Fournisseurs", privacy) {
            if (ai == null) LoadingRow()
            providers.forEach { p ->
                Line({ editing = Editing(p) }) {
                    Column(Modifier.weight(1f)) {
                        Text(p["name"].str)
                        Sub(status[p.id] ?: "Vérification…")
                    }
                    Chevron()
                }
            }
            if (ai != null) ButtonLine("Ajouter un fournisseur") { editing = Editing(null) }
        }
        if (ai != null && providers.isNotEmpty()) Group {
            LabelLine("Nouvelles conversations", Hub.aiLabel(Hub.aiChoice(ai["default"]))) { picking = "default" }
            LabelLine("Rapport du matin", if (ai["report"].isNil) "Sans IA" else Hub.aiLabel(Hub.aiChoice(ai["report"]))) { picking = "report" }
        }
    }
    editing?.let { ProviderSheet(it.provider) { editing = null } }
    picking?.let { k ->
        AiPicker(Hub.aiChoice(ai?.get(k) ?: J(null)), allowNone = k == "report", onPick = { c -> Hub.go { setChoice(k, c) } }) { picking = null }
    }
}

@Composable
private fun LabelLine(title: String, value: String, onClick: () -> Unit) = Line(onClick) {
    Column(Modifier.weight(1f)) {
        Text(title)
        Sub(value, maxLines = 1)
    }
    Chevron()
}

private suspend fun setEnabled(v: Boolean) {
    try {
        val on = API.post("/api/settings", mapOf("hermes" to v))["hermes"].bool
        Hub.ov = J(Hub.ov?.dict.orEmpty() + ("hermes" to on))
        if (!on && Hub.tab == Tab.Chat) Hub.tab = Tab.Server
    } catch (e: APIError) {
        Hub.fail(e)
    }
}

private suspend fun setChoice(k: String, c: AiChoice?) {
    try { Hub.ai = API.post("/api/assistant/settings", mapOf(k to c?.json)) } catch (e: APIError) { Hub.fail(e) }
}
