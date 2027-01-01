package com.lbouzac.pvehub

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.security.SecureRandom
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import org.json.JSONException

// Portage de ios/Sources/PVEHub/ChatView.swift

// ---- Modèle des conversations (gardées sur le serveur : les mêmes sur tous les appareils)
data class Approval(
    val command: String = "", val description: String = "", val choices: List<String> = emptyList(), val requestId: String = "", val answer: String? = null,
)

private var msgIds = 0L

data class Msg(
    val role: String, val content: String,
    val sent: String? = null, // texte réellement envoyé (avec les notes de contexte)
    val tools: List<String> = emptyList(), val approvals: List<Approval> = emptyList(), val typing: Boolean = false, val runId: String? = null,
    val by: String? = null, // nom du fournisseur qui a répondu
    val done: Map<String, String> = emptyMap(), val id: Long = ++msgIds,
) {
    constructor(j: J) : this(
        j["role"].str, j["content"].str, j["sent"].orNull(), j["tools"].strs,
        j["approvals"].arr.map { Approval(it["command"].str, it["description"].str, it["choices"].strs, it["request_id"].str, it["answer"].orNull()) },
        j["typing"].bool, j["runId"].orNull(), j["by"].orNull(), j["done"].dict.mapValues { J(it.value).str },
    )

    /** « en cours » n'est enregistré que pour une réponse suivie par le serveur : elle pourra reprendre */
    val json: Map<String, Any?>
        get() = buildMap {
            put("role", role); put("content", content)
            sent?.let { put("sent", it) }
            if (tools.isNotEmpty()) put("tools", tools)
            if (approvals.isNotEmpty()) put("approvals", approvals.map { a ->
                mapOf("command" to a.command, "description" to a.description, "choices" to a.choices, "request_id" to a.requestId) +
                    if (a.answer == null) emptyMap() else mapOf("answer" to a.answer)
            })
            runId?.let { put("runId", it); if (typing) put("typing", true) }
            by?.let { put("by", it) }
            if (done.isNotEmpty()) put("done", done)
        }

    fun warn(text: String) = copy(content = content + (if (content.isEmpty()) "" else "\n\n") + text)
}

private fun J.orNull(): String? = str.ifEmpty { null }

data class Conv(
    val id: String? = null, val title: String = "", val report: String? = null,
    val ai: AiChoice? = null, // fournisseur et modèle choisis pour cette conversation
    val messages: List<Msg> = emptyList(),
)

/** Objet JSON gardé dans les préférences, {} si absent ou illisible */
private fun saved(key: String): J = try { J.parse(prefs.getString(key, null) ?: "{}") } catch (_: JSONException) { J(null) }
private fun parseAction(code: String): Map<String, Any?>? = try { J.parse(code).dict.ifEmpty { null } } catch (_: JSONException) { null }
private fun oneLine(s: String) = s.replace(Regex("\\s+"), " ").trim().take(60)

/** À n'utiliser que sur le fil principal, comme Hub */
class ChatModel {
    var conv by mutableStateOf(Conv())
        private set
    var chats by mutableStateOf(emptyList<J>())
        private set
    var busy by mutableStateOf(false)
        private set
    var prompt by mutableStateOf("")
    private var pending = emptyList<String>()
    private val following = mutableMapOf<String, Job>()
    private var saving: Pair<String, Job>? = null

    private fun update(id: Long, f: (Msg) -> Msg) { conv = conv.copy(messages = conv.messages.map { if (it.id == id) f(it) else it }) }
    private fun add(m: Msg) { conv = conv.copy(messages = conv.messages + m) }

    // ---- liste et ouverture
    suspend fun loadChats() { tryGet { API.get("/api/chats") }?.let { chats = it["chats"].arr } }
    suspend fun initChats() {
        loadChats()
        prefs.getString("chatId", null)?.let { id -> if (conv.messages.isEmpty() && chats.any { it.id == id }) openConv(id, quiet = true) }
    }
    private fun switchTo(c: Conv) {
        stopFollowing() // la réponse en cours continue côté serveur ; on s'y raccroche en revenant
        conv = c
        pending = emptyList()
        busy = false
        prefs.edit().putString("chatId", c.id).apply()
    }
    fun reset() {
        switchTo(Conv())
        chats = emptyList()
        prompt = ""
    }
    private fun show() {
        Hub.tab = Tab.Chat
        Hub.path.clear()
    }
    suspend fun openConv(id: String, quiet: Boolean = false) {
        val c = try { API.get("/api/chats/get", mapOf("id" to id)) } catch (e: APIError) {
            if (!quiet) Hub.fail(e)
            return
        }
        switchTo(Conv(c.id, c["title"].str, c["report"].orNull(), AiChoice.of(c["ai"]), c["messages"].arr.map { Msg(it) }))
        if (!quiet) show()
        resumeRuns()
        autoLxc()
    }
    fun newConv() = switchTo(Conv())

    /** Assistant de la conversation, sinon celui des nouvelles conversations (Réglages) */
    val currentAi: AiChoice?
        get() = conv.ai?.takeIf { Hub.aiProvider(it.provider) != null } ?: Hub.aiChoice(Hub.ai?.get("default") ?: J(null))
    fun setAi(c: AiChoice) {
        conv = conv.copy(ai = c)
        save()
    }

    suspend fun deleteConv(id: String) {
        try { API.post("/api/chats/delete", mapOf("id" to id)) } catch (e: APIError) { return Hub.fail(e) }
        chats = chats.filter { it.id != id }
        if (conv.id == id) newConv()
    }

    /** Nouvelle conversation avec la question prête (modifiable) ; le contexte part avec, sans encombrer le chat */
    fun ask(question: String, context: String?) {
        switchTo(Conv(title = oneLine(question)))
        context?.let(::addNote)
        prompt = question
        show()
    }

    private fun addNote(text: String) {
        pending = pending + "[PVE Hub] $text"
        add(Msg("note", text))
    }

    private fun save() {
        if (conv.messages.isEmpty()) return
        if (conv.id == null) {
            conv = conv.copy(id = ByteArray(8).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) })
            prefs.edit().putString("chatId", conv.id).apply()
        }
        if (conv.title.isEmpty()) conv.messages.firstOrNull { it.role == "user" }?.let { conv = conv.copy(title = oneLine(it.content)) }
        val c = conv
        val id = c.id!!
        // liste à jour sans attendre le serveur
        val entry = mapOf("id" to id, "title" to c.title, "updated" to System.currentTimeMillis() / 1000.0, "count" to c.messages.size, "report" to c.report)
        chats = listOf(J(entry)) + chats.filter { it.id != id }
        saving?.let { (of, job) -> if (of == id) job.cancel() } // remplacé par cet enregistrement-ci, plus récent
        saving = id to Hub.go {
            delay(400)
            try {
                API.post("/api/chats/save", mapOf("id" to id, "title" to c.title, "report" to c.report, "ai" to c.ai?.json, "messages" to c.messages.map { it.json }))
            } catch (e: APIError) {
                Hub.toast("❌ Conversation non enregistrée : ${e.message}")
            }
        }
    }

    // ---- envoi et suivi des réponses
    suspend fun send(text0: String? = null) {
        val text = (text0 ?: prompt).trim()
        if (text.isEmpty() || busy) return
        if (text0 == null) prompt = ""
        add(Msg("user", text, sent = (if (pending.isEmpty()) "" else pending.joinToString("\n") + "\n\n") + text))
        pending = emptyList()
        save() // la question est gardée même si l'app se ferme
        val convId = conv.id
        val history = conv.messages.filter { it.role != "note" }.map { mapOf("role" to it.role, "content" to (it.sent ?: it.content)) }.filter { it["content"] != "" }
        val ai = currentAi
        val reply = Msg("assistant", "", typing = true, by = Hub.aiProvider(ai?.provider)?.get("name")?.str)
        add(reply)
        busy = true
        try {
            val run = API.post("/api/chat", mapOf("messages" to history, "conv" to convId, "provider" to ai?.provider, "model" to ai?.model))["run_id"].str
            if (conv.id != convId) return // conversation quittée entre-temps : le serveur y rangera la réponse
            update(reply.id) { it.copy(runId = run) }
            save() // le serveur suit la réponse : l'app peut se fermer
            follow(run)
        } catch (e: APIError) {
            if (conv.id != convId) return
            update(reply.id) { it.copy(content = "⚠️ ${e.message}", typing = false) }
            busy = false
            save()
        }
    }

    fun stopFollowing() {
        following.values.forEach { it.cancel() }
        following.clear()
    }
    /** Réponses encore en cours dans la conversation affichée (après réouverture de l'app ou d'une conversation) */
    fun resumeRuns() = conv.messages.forEach { m -> if (m.role == "assistant" && m.typing) m.runId?.let(::follow) }

    /** Abonnement à une réponse suivie par le serveur ; il rejoue tout depuis le début (reprise sans perte) */
    private fun follow(runId: String) {
        val id = conv.messages.firstOrNull { it.runId == runId }?.id ?: return
        if (runId in following) return
        busy = true
        following[runId] = Hub.go {
            // réseau coupé : le serveur continue la réponse, on se raccroche dès qu'il répond
            while (!listen(runId, id)) delay(2000)
            following -= runId
            busy = false
            save()
            autoRun(id)
            autoLxc()
        }
    }

    /** Suit la réponse jusqu'au bout ; false si la connexion a été coupée avant */
    private suspend fun listen(runId: String, id: Long): Boolean {
        val before = conv.messages.first { it.id == id }
        var m = before.copy(content = "", tools = emptyList(), approvals = emptyList(), typing = true)
        var ended = false
        var painted = 0L
        fun paint(force: Boolean) {
            val now = System.currentTimeMillis()
            if (!force && now - painted < 80) return
            painted = now
            update(id) { m.copy(done = it.done) }
        }
        val code = try {
            API.stream("/api/chat/stream", mapOf("run" to runId)) { data ->
                val j = try { J.parse(data) } catch (_: JSONException) { return@stream }
                when (val event = j["event"].str) {
                    "message.delta" -> m = m.copy(content = m.content + j["delta"].str)
                    "tool.started" -> j["tool"].str.let { if (it.isNotEmpty() && it !in m.tools) m = m.copy(tools = m.tools + it) }
                    "approval.request" -> {
                        val known = before.approvals.getOrNull(m.approvals.size)
                        m = m.copy(approvals = m.approvals + Approval(j["command"].str, j["description"].str, j["choices"].strs, j["request_id"].str, known?.answer))
                        val ask = "🛡️ ${m.by ?: "L'assistant"} demande une autorisation"
                        if (known == null && Hub.toasts.none { it.text == ask }) Hub.toast(ask) // le flux est rejoué à chaque reprise
                    }
                    "approval.responded" -> {
                        val k = m.approvals.indexOfFirst { it.answer == null }
                        m = m.copy(approvals = m.approvals.mapIndexed { i, a -> if (i == k) a.copy(answer = j["choice"].str) else a })
                    }
                    "run.completed" -> if (j["output"].str.isNotEmpty()) m = m.copy(content = j["output"].str)
                    "run.failed", "run.interrupted" -> m = m.warn("⚠️ " + j["error"].str.ifEmpty { "L'assistant a échoué" })
                    "run.cancelled" -> m = m.warn("_(annulé)_")
                    "pvehub.end" -> ended = true
                    else -> if (event.isEmpty()) return@stream
                }
                paint(j["event"].str != "message.delta")
            }
        } catch (_: NetworkError) {
            return ended.also { if (it) update(id) { o -> m.copy(typing = false, done = o.done) } }
        }
        if (code == 404) { // serveur redémarré : la réponse a peut-être été enregistrée avant
            val kept = tryGet { API.get("/api/chats/get", mapOf("id" to conv.id.orEmpty())) }?.get("messages")?.arr.orEmpty()
                .firstOrNull { it["runId"].str == runId && !it["typing"].bool }
            m = kept?.let { Msg(it).copy(id = id) } ?: before.copy(content = "").warn("⚠️ Réponse interrompue (PVE Hub a redémarré). Repose ta question.")
            ended = true
        } else if (code == 401) {
            stopFollowing() // on se raccrochera après la reconnexion
            return false
        } else if (code !in 200..299) return false
        if (ended) update(id) { m.copy(typing = false, done = it.done + m.done) }
        return ended
    }

    suspend fun answerApproval(m: Msg, index: Int, choice: String) {
        try {
            API.post("/api/chat/approval", mapOf("run_id" to m.runId, "choice" to choice, "request_id" to m.approvals[index].requestId))
        } catch (e: APIError) {
            return Hub.fail(e)
        }
        update(m.id) { o -> o.copy(approvals = o.approvals.mapIndexed { i, a -> if (i == index) a.copy(answer = choice) else a }) }
        save()
    }

    // ---- actions proposées par l'assistant (blocs ```pvehub)
    private fun mark(id: Long, key: String, res: String) = update(id) { it.copy(done = it.done + (key to res)) }
    private fun report(id: Long, convId: String?, code: String, a: Map<String, Any?>, res: String, ok: String) {
        if (conv.id != convId) return // conversation quittée pendant l'action
        mark(id, code, res)
        addNote("${Hub.describe(a)} → ${if (res == "OK") ok else res}")
        save()
    }
    suspend fun runBlock(id: Long, code: String) {
        val a = parseAction(code) ?: return
        val convId = conv.id
        report(id, convId, code, a, Hub.runAction(a) ?: return, "terminé")
    }
    /** Actions pré-autorisées (Autorisations) : exécutées dès que l'assistant les propose */
    private suspend fun autoRun(id: Long) {
        val m = conv.messages.firstOrNull { it.id == id } ?: return
        val convId = conv.id
        for (code in matches(ACTION_RE, m.content)) {
            val a = parseAction(code) ?: continue
            if (!autoAllowed(a["action"] as? String ?: continue) || code in m.done || conv.id != convId) continue
            mark(id, code, "…")
            report(id, convId, code, a, Hub.runAction(a, skipConfirm = true) ?: "annulé", "fait automatiquement")
        }
    }

    // ---- demandes « lxc-approve » : un bouton au lieu de copier-coller dans le Shell
    private fun grants() = saved("lxcGrants")["l"].arr.filter { it["until"].num > System.currentTimeMillis() }
    suspend fun approveLxc(id: Long, g: String, auto: Boolean = false, remember: String? = null): Boolean {
        val convId = conv.id
        try { API.post("/api/lxc/approve", mapOf("grant" to g)) } catch (e: APIError) { Hub.fail(e, 6.0); return false }
        if (remember != null) { // « Pendant 1 h » / « Toute la conversation » : la même demande passe ensuite toute seule
            val hour = remember == "hour"
            val new = mapOf("g" to g, "conv" to if (hour) null else convId, "until" to System.currentTimeMillis() + if (hour) 3_600_000L else 86_400_000L)
            val l = grants().filter { it["g"].str != g }.map { it.dict } + new
            prefs.edit().putString("lxcGrants", jsonOf(mapOf("l" to l)).toString()).apply()
            Hub.toast(if (hour) "Autorisé pendant 1 h" else "Autorisé pour cette conversation")
        }
        if (conv.id != convId) return false
        mark(id, "lxc:$g", if (auto) "AUTO" else "OK")
        addNote("Autorisation écrite sur l'hôte${if (auto) " (automatiquement)" else ""} : $g")
        save()
        return true
    }
    private suspend fun autoLxc() {
        val m = conv.messages.lastOrNull() ?: return
        if (!Hub.exec || m.typing || m.role != "assistant") return
        val ok = grants().filter { it["conv"].isNil || it["conv"].str == conv.id }.map { it["g"].str }
        val todo = lxcGrants(m.content).filter { "lxc:$it" !in m.done && it in ok }
        if (todo.isEmpty() || !todo.all { approveLxc(m.id, it, auto = true) }) return
        send("C'est autorisé, tu peux continuer.") // l'assistant attend la suite
    }

    // ---- rapport du matin
    private suspend fun openReport(rep: J) {
        if (!Hub.hermes) return showText("Rapport du matin", rep["text"].str)
        // chaque rapport a sa conversation : on peut répondre juste en dessous
        chats.firstOrNull { it["report"].str == rep.id }?.let { return openConv(it.id) }
        val title = "Rapport du ${dayFull(rep["ts"].num)}"
        switchTo(Conv(title = title, report = rep.id, messages = listOf(Msg("assistant", "☀️ **$title**\n\n${rep["text"].str}"))))
        save()
        show()
    }
    private suspend fun reports() = tryGet { API.get("/api/reports") }?.get("reports")?.arr.orEmpty()
    suspend fun openLatestReport() { reports().firstOrNull()?.let { openReport(it) } }
    suspend fun reportNow() {
        val started = try { API.post("/api/report/now")["started"].num } catch (e: APIError) { return Hub.fail(e) }
        val t = Hub.toast(if (Hub.hermes) "⏳ L'assistant rédige le rapport…" else "⏳ Préparation du rapport…", 600.0)
        try {
            repeat(100) { // jusqu'à 5 min : l'assistant peut prendre son temps
                delay(3000)
                reports().firstOrNull { it["ts"].num >= started }?.let { return openReport(it) }
            }
        } finally {
            Hub.dismissToast(t)
        }
        Hub.toast("Le rapport n'est pas arrivé : regarde le journal de PVE Hub.", 7.0)
    }
}

// ---- Écran de l'assistant
@Composable
fun ChatView() {
    val chat = Hub.chat
    val conv = chat.conv
    var perms by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize()) {
        TopBar("Assistant", nav = { IconButton({ Hub.push(Route.Chats) }) { Icon(Icons.Default.History, "Conversations") } }, actions = {
            IconButton({ perms = true }) { Icon(Icons.Default.Security, "Autorisations") }
            IconButton({ chat.newConv() }) { Icon(Icons.Default.Edit, "Nouvelle conversation") }
        }, settings = true)
        Row(Modifier.padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            if (Hub.aiProviders.isNotEmpty()) FilledTonalButton({ picking = true }, Modifier.weight(1f, fill = false), contentPadding = PaddingValues(12.dp, 4.dp)) {
                Text(Hub.aiLabel(chat.currentAi), Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Default.ArrowDropDown, "Changer d'assistant")
            }
            if (conv.messages.isNotEmpty() && conv.title.isNotEmpty()) Box(Modifier.weight(1f)) { Sub(conv.title, maxLines = 1) }
        }
        if (conv.messages.isEmpty()) Column(
            Modifier.weight(1f).fillMaxWidth().padding(24.dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
        ) {
            Text("Demande à l'assistant comment va ton serveur, ou ce qu'il ferait.", color = secondary, textAlign = TextAlign.Center)
            listOf("Comment va mon serveur ?", "Quelle machine consomme le plus ?").forEach { q ->
                FilledTonalButton({ Hub.go { chat.send(q) } }, enabled = !chat.busy) { Text(q) }
            }
        } else {
            // liste retournée : elle reste collée au bas pendant la réponse, sauf si on remonte pour lire
            val list = rememberLazyListState()
            LaunchedEffect(conv.messages.size, conv.id) { list.scrollToItem(0) }
            val last = conv.messages.last().id
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(), list, PaddingValues(16.dp, 10.dp), reverseLayout = true,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.Top),
            ) { items(conv.messages.asReversed(), { it.id }) { MessageView(it, it.id == last) } }
        }
        Composer(chat)
    }
    if (perms) PermsSheet { perms = false }
    if (picking) AiPicker(chat.currentAi, onPick = { it?.let(chat::setAi) }) { picking = false }
}

@Composable
private fun Composer(chat: ChatModel) = Row(Modifier.padding(16.dp, 8.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
    OutlinedTextField(
        chat.prompt, { chat.prompt = it }, Modifier.weight(1f), placeholder = { Text("Message") }, maxLines = 5, shape = RoundedCornerShape(24.dp),
    )
    FilledIconButton({ Hub.go { chat.send() } }, Modifier.size(52.dp), enabled = !chat.busy && chat.prompt.isNotBlank()) {
        Icon(Icons.AutoMirrored.Filled.Send, "Envoyer")
    }
}

@Composable
private fun Bubble(color: Color, modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) =
    Column(modifier.background(color, RoundedCornerShape(18.dp)).padding(14.dp, 10.dp), Arrangement.spacedBy(8.dp), content = content)

/** Une bulle : texte (markdown simple), blocs de code, actions, choix, autorisations */
@Composable
private fun MessageView(m: Msg, last: Boolean) {
    when (m.role) {
        "note" -> Text(m.content, Modifier.fillMaxWidth(), color = secondary, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        "user" -> Box(Modifier.fillMaxWidth().padding(start = 40.dp), Alignment.CenterEnd) {
            Bubble(accentColor) { SelectionContainer { Text(m.content, color = MaterialTheme.colorScheme.onPrimary) } }
        }
        else -> Bubble(MaterialTheme.colorScheme.surface, Modifier.fillMaxWidth()) {
            if (m.tools.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                m.tools.forEach { t ->
                    Row(Modifier.background(fill, RoundedCornerShape(50)).padding(8.dp, 3.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                        Icon(Icons.Default.Build, null, Modifier.size(12.dp), tint = secondary)
                        Text(t, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }
            if (m.content.isEmpty()) {
                if (!m.typing) Sub("(réponse vide)") else if (m.approvals.none { it.answer == null }) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            } else {
                remember(m.content) { splitMessage(m.content) }.forEach { (lang, text) -> Part(m, last, lang, text) }
                lxcGrants(m.content).forEach { LxcCard(m, it) }
            }
            m.approvals.forEachIndexed { i, a -> ApprovalCard(m, i, a) }
            m.by?.let { Text(it, color = secondary, style = MaterialTheme.typography.labelSmall) }
        }
    }
}

private val CHOICE_PREFIX = Regex("^(?:[-*]|\\d+[.)])\\s+")

@Composable
private fun Part(m: Msg, last: Boolean, lang: String?, text: String) {
    val code = text.trim()
    when (lang) {
        null -> SelectionContainer { Text(styled(text)) }
        // réponses proposées : des boutons, seulement sur le dernier message
        "choix" -> if (last && !m.typing) Choices(code.lines().map { it.replace(CHOICE_PREFIX, "").trim() }.filter { it.isNotEmpty() }.take(6), enabled = !Hub.chat.busy) {
            Hub.go { Hub.chat.send(it) }
        }
        "pvehub" -> ActionCard(m, code)
        else -> CodeBox(lang, code)
    }
}

@Composable
private fun styled(text: String): AnnotatedString {
    val grey = fill
    val tint = accentColor
    return remember(text, grey, tint) {
        buildAnnotatedString {
            markdown(text).forEach { s ->
                val style = SpanStyle(
                    fontWeight = if (s.bold) FontWeight.Bold else null, fontStyle = if (s.italic) FontStyle.Italic else null,
                    fontFamily = if (s.code) FontFamily.Monospace else null, background = if (s.code) grey else Color.Unspecified,
                )
                if (s.link == null) withStyle(style) { append(s.text) }
                else withLink(LinkAnnotation.Clickable(s.link, TextLinkStyles(style.copy(color = tint, textDecoration = TextDecoration.Underline))) { openUrl(s.link) }) { append(s.text) }
            }
        }
    }
}

private val SHELLS = setOf("bash", "sh", "shell", "console", "zsh", "terminal")

@Composable
private fun CodeBox(lang: String, code: String) {
    val shell = lang in SHELLS
    val text = if (shell) code.replace(Regex("(?m)^\\$ "), "") else code
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, RoundedCornerShape(10.dp))) {
        Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(lang.ifEmpty { "code" }, Modifier.weight(1f), color = secondary, style = MaterialTheme.typography.labelMedium)
            TextButton({ copyText(text) }) { Text("Copier") }
            if (shell && Hub.exec) TextButton({ Hub.runInExec(command = text) }) { Text("Commandes") } // préremplie, rien n'est lancé sans toi
        }
        SelectionContainer(Modifier.horizontalScroll(rememberScrollState()).padding(10.dp, 0.dp, 10.dp, 10.dp)) {
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, softWrap = false)
        }
    }
}

@Composable
private fun Card(icon: ImageVector, title: String, content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background, RoundedCornerShape(12.dp)).padding(12.dp), Arrangement.spacedBy(8.dp),
) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(18.dp), tint = Orange)
        Text(title, style = MaterialTheme.typography.titleSmall)
    }
    content()
}

/** Boutons qui passent à la ligne */
@Composable
private fun Choices(options: List<String>, primary: String? = null, enabled: Boolean = true, onPick: (String) -> Unit) =
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { o ->
            if (o == primary) Button({ onPick(o) }, enabled = enabled) { Text(o) } else OutlinedButton({ onPick(o) }, enabled = enabled) { Text(o) }
        }
    }

@Composable
private fun ActionCard(m: Msg, code: String) {
    val a = remember(code) { parseAction(code) }
    if (a == null) { if (m.typing) Sub("Action en préparation…"); return }
    Card(Icons.Default.Bolt, Hub.describe(a)) {
        when (val done = m.done[code]) {
            null -> if (!m.typing) Button({ Hub.go { Hub.chat.runBlock(m.id, code) } }) { Text("Exécuter") }
            "OK" -> Sub("✓ Fait", Green)
            "…" -> Sub("⏳ En cours…")
            else -> Sub("✕ $done", Red)
        }
    }
}

@Composable
private fun LxcCard(m: Msg, g: String) {
    val words = g.split(" ")
    Card(Icons.Default.Security, "Autoriser ${words[0]} dans la machine ${words.getOrElse(1) { "" }}") {
        g.substringAfter(" -- ", "").let { if (it.isNotEmpty()) Text("Commande : $it", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        when (val done = m.done["lxc:$g"]) {
            "OK" -> Sub("✓ Autorisé", Green)
            "AUTO" -> Sub("✓ Autorisé automatiquement", Green)
            null -> if (!m.typing) {
                if (!Hub.exec) Sub("Active la section Commandes pour autoriser d'ici.")
                else Choices(listOf("Autoriser", "Pendant 1 h", "Toute la conversation"), "Autoriser") { o ->
                    Hub.go { Hub.chat.approveLxc(m.id, g, remember = when (o) { "Pendant 1 h" -> "hour"; "Toute la conversation" -> "conv"; else -> null }) }
                }
            }
            else -> Sub("✕ $done", Red)
        }
    }
}

private val CHOICE = mapOf("once" to "Autoriser", "session" to "Pour la session", "always" to "Toujours", "deny" to "Refuser")

@Composable
private fun ApprovalCard(m: Msg, i: Int, a: Approval) {
    // réponse d'un fournisseur direct (run « pvh_ ») : « Pour cette conversation » vaut pour ses commandes suivantes
    val local = m.runId?.startsWith("pvh_") == true
    fun label(c: String) = if (local && c == "session") "Pour cette conversation" else CHOICE[c] ?: c
    val who = m.by ?: "Hermes"
    var sending by remember { mutableStateOf(false) }
    Card(Icons.Default.Security, if (local) "$who veut lancer une commande" else "$who demande l'autorisation") {
        if (a.description.isNotEmpty()) Sub(a.description)
        if (a.command.isNotEmpty()) SelectionContainer { Text(a.command, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
        if (a.answer == "deny") Sub("✕ Refusé", Red)
        else if (a.answer != null) Sub("✓ ${label(a.answer)}", Green)
        else if (!m.typing) Sub("Demande expirée")
        else {
            val choices = a.choices.ifEmpty { listOf("once", "deny") }
            Choices(choices.map(::label), "Autoriser", enabled = !sending) { l ->
                sending = true
                Hub.go { Hub.chat.answerApproval(m, i, choices.first { label(it) == l }); sending = false }
            }
            if (local) Text(
                "« Pour cette conversation » : ses commandes suivantes partiront sans te demander jusqu'à la fin de ce chat.",
                color = secondary, style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

// ---- Conversations
@Composable
fun ChatsView() {
    val chat = Hub.chat
    var q by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { chat.loadChats() }
    val s = q.trim().lowercase()
    val days = chat.chats.filter { s in it["title"].str.lowercase() }.groupBy { dayLabel(it["updated"].num) }
    Screen("Conversations", onRefresh = { chat.loadChats() }) {
        item { InputField(q, { q = it }, "Rechercher") }
        item {
            Group {
                LinkRow(Icons.Default.Edit, accentColor, "Nouvelle conversation", onClick = { chat.newConv(); Hub.path.clear() })
                if (days.isEmpty()) LoadingRow(if (s.isEmpty()) "Aucune conversation pour l'instant." else "Aucun résultat.")
            }
        }
        days.forEach { (day, l) ->
            item {
                Group(day) {
                    l.forEach { c ->
                        val title = c["title"].str.ifEmpty { "Conversation" }
                        Line({ Hub.go { chat.openConv(c.id) } }) {
                            Column(Modifier.weight(1f)) {
                                Text((if (c["report"].str.isEmpty()) "" else "☀️ ") + title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Sub("${plural(c["count"].int, "message")} · ${hm(c["updated"].num)}${if (c.id == chat.conv.id) " · en cours" else ""}")
                            }
                            IconButton({
                                Hub.go { if (Dialog.confirm("Supprimer la conversation ?", title, "Supprimer", danger = true)) chat.deleteConv(c.id) }
                            }) { Icon(Icons.Default.Delete, "Supprimer $title", tint = secondary) }
                        }
                    }
                }
            }
        }
        item { Footer("Les conversations sont gardées sur le serveur : tu les retrouves sur tous tes appareils. Les 100 plus récentes sont conservées.") }
    }
}

// ---- Autorisations de l'assistant
/** Seules les actions d'AUTO_OK, jamais les destructrices, même si les préférences disent autre chose */
private fun autoAllowed(action: String) = Hub.AUTO_OK.any { it.first == action } && saved("auto")[action].bool

@Composable
fun PermsSheet(onDismiss: () -> Unit) {
    var auto by remember { mutableStateOf(saved("auto").dict) }
    FullSheet("Autorisations", onDismiss, cancel = null, action = "OK") {
        Group(
            "L'assistant peut, sans demander",
            "Quand l'assistant propose une de ces actions, elle s'exécute tout de suite. Forcer l'arrêt, restaurer et supprimer demandent toujours ta confirmation.",
        ) {
            Hub.AUTO_OK.forEach { (k, label) ->
                SwitchLine(J(auto[k]).bool, onChange = { auto = auto + (k to it); prefs.edit().putString("auto", jsonOf(auto).toString()).apply() }) { Text(label) }
            }
        }
        Group("Ses propres commandes", "« Toujours » est retenu par Hermes lui-même ; pour l'annuler, modifie sa configuration.") {
            LinkRow(
                Icons.Default.Security, Orange, "Validation dans la conversation",
                "Chaque commande que l'assistant veut lancer attend ton accord : Autoriser, Pour cette conversation ou Refuser. Avec Hermes, « Toujours » est aussi proposé.",
            )
        }
    }
}
