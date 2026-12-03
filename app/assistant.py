"""Assistant de PVE Hub : fournisseurs d'IA et enquête par commandes, chacune validée par l'utilisateur.

Claude passe par le SDK officiel `anthropic` ; les autres (DeepSeek, Mistral, Qwen, OpenAI, Gemini, OpenRouter,
Ollama…) par le format OpenAI ; Hermes garde son API « runs » dans server.py. Ce module ne connaît ni le serveur
HTTP ni les fichiers : server.py lui passe de quoi émettre un événement, demander l'accord et lancer une commande.
"""
import json
import os
import re
import sys
import urllib.error
import urllib.request

LIB = os.path.join(os.path.dirname(os.path.abspath(__file__)), "lib")  # SDK installé par l'installeur
if os.path.isdir(LIB):
    sys.path.insert(0, LIB)
try:
    import anthropic
except ImportError:  # seul Claude est alors indisponible
    anthropic = None

# préréglage -> type, nom, adresse de base (vide = à saisir), exemple d'adresse
PRESETS = {
    "claude": {"type": "anthropic", "name": "Claude", "url": "https://api.anthropic.com"},
    "openai": {"type": "openai", "name": "OpenAI", "url": "https://api.openai.com/v1"},
    "gemini": {"type": "openai", "name": "Gemini", "url": "https://generativelanguage.googleapis.com/v1beta/openai"},
    "deepseek": {"type": "openai", "name": "DeepSeek", "url": "https://api.deepseek.com"},
    "mistral": {"type": "openai", "name": "Mistral", "url": "https://api.mistral.ai/v1"},
    "qwen": {"type": "openai", "name": "Qwen", "url": "https://dashscope-intl.aliyuncs.com/compatible-mode/v1"},
    "openrouter": {"type": "openai", "name": "OpenRouter", "url": "https://openrouter.ai/api/v1"},
    "ollama": {"type": "openai", "name": "Ollama", "url": "", "hint": "http://192.168.1.30:11434/v1"},
    "hermes": {"type": "hermes", "name": "Hermes", "url": "", "hint": "http://192.168.1.20:8642"},
    "custom": {"type": "openai", "name": "Autre", "url": "", "hint": "https://…/v1"},
}
# shortcut: modèles Claude qui acceptent fallbacks="default" ; à revoir quand Anthropic en ajoute
FALLBACK_MODELS = ("claude-opus-5", "claude-sonnet-5-5", "claude-fable-5", "claude-mythos-5")
MAX_CMDS, MAX_OUT = 25, 8000

TOOL_NAME = "run_command"
TOOL_DESC = ("Lance une commande shell pour enquêter : sur l'hôte Proxmox (target=host), dans un conteneur "
             "(target=lxc, via pct exec) ou dans une VM (target=qemu, via l'agent QEMU). L'utilisateur valide chaque "
             "commande avant qu'elle parte. Préfère des commandes qui ne modifient rien. Renvoie le code de sortie et "
             "la fin de la sortie (60 s au plus, secrets masqués).")
SCHEMA = {"type": "object", "properties": {
    "target": {"type": "string", "enum": ["host", "lxc", "qemu"], "description": "Où lancer la commande"},
    "vmid": {"type": "integer", "description": "ID du conteneur ou de la VM (obligatoire pour lxc et qemu)"},
    "command": {"type": "string", "description": "La commande shell"},
    "reason": {"type": "string", "description": "Pourquoi, en une phrase courte pour l'utilisateur"}},
    "required": ["target", "command", "reason"]}


class AiError(Exception):
    pass


# ---------------------------------------------------------------- outils communs

SECRET = re.compile(r"(?i)([\w.-]*(?:pass(?:word|wd|phrase)?|token|secret|key)[\"']?\s*[=:]\s*)(\"[^\"\n]*\"|'[^'\n]*'|[^\s,;]+)")
BEARER = re.compile(r"(?i)\b(bearer\s+)[\w.~+/=-]+")
PEM = re.compile(r"-----BEGIN [A-Z ]*PRIVATE KEY-----.*?-----END [A-Z ]*PRIVATE KEY-----", re.S)


def mask(s):
    """Masque les secrets courants avant envoi à l'IA (au mieux : un secret sans nom reconnaissable passe)."""
    return BEARER.sub(r"\1•••", SECRET.sub(r"\1•••", PEM.sub("[clé privée masquée]", s)))


def clip(s):
    return s if len(s) <= MAX_OUT else "(…début coupé…)\n" + s[-MAX_OUT:]


def check_args(a):
    """Paramètres de run_command venus de l'IA (non fiables) : None si valides, sinon le message à lui renvoyer."""
    if not isinstance(a, dict) or a.get("target") not in ("host", "lxc", "qemu"):
        return "Paramètres invalides : target vaut host, lxc ou qemu."
    if not isinstance(a.get("command"), str) or not a["command"].strip() or len(a["command"]) > 4000:
        return "Paramètres invalides : command (texte, 4000 caractères au plus) est obligatoire."
    if a["target"] != "host" and not (isinstance(a.get("vmid"), int) and 100 <= a["vmid"] <= 999999999):
        return "Paramètres invalides : vmid (entier) est obligatoire pour lxc et qemu."
    return None


def tool_result(a, state, ask, run):
    """Valide, demande l'accord, lance ; renvoie le texte rendu à l'IA."""
    bad = check_args(a)
    if bad:
        return bad
    state["n"] += 1
    if state["n"] > MAX_CMDS:
        return f"Limite de {MAX_CMDS} commandes atteinte pour ce message : conclus avec ce que tu sais."
    if ask(a) == "deny":
        return "L'utilisateur a refusé cette commande. Ne la relance pas : propose autre chose ou conclus."
    code, out = run(a)
    return f"Code de sortie : {code}\n{clip(mask(out or ''))}"


def run_agent(p, model, system, history, emit, ask, run, tools=True):
    """Répond en flux (emit message.delta) et enquête : ask(args) -> once|session|deny, run(args) -> (code, sortie).

    Lève AiError si le fournisseur échoue ; émet run.completed à la fin."""
    history = [m for m in history if m["content"].strip()]
    state = {"n": 0, "gap": False}

    def on_text(t):
        if state["gap"] and t.strip():  # nouveau paragraphe après une commande
            emit({"event": "message.delta", "delta": "\n\n"})
            state["gap"] = False
        emit({"event": "message.delta", "delta": t})

    def tool(a):
        state["gap"] = True
        return tool_result(a, state, ask, run)
    (_claude_loop if p["type"] == "anthropic" else _openai_loop)(p, model, system, history, on_text, tool if tools else None)
    emit({"event": "run.completed"})


def list_models(p):
    if p["type"] == "anthropic":
        with _claude_errors(p):
            return [m.id for m in _claude(p).models.list()]
    with _http(p, "/models") as r:
        data = json.loads(r.read() or b"{}").get("data") or []
    return sorted(str(m.get("id")) for m in data if isinstance(m, dict) and m.get("id"))


def complete(p, model, system, user):
    """Réponse simple sans outil (rapport du matin)."""
    if p["type"] == "anthropic":
        with _claude_errors(p):
            msg = _claude(p).beta.messages.create(model=model, max_tokens=16000, system=system,
                                                  messages=[{"role": "user", "content": user}], **_fallback(p, model))
        if msg.stop_reason == "refusal":
            raise AiError(f"{p['name']} a refusé de répondre")
        return "".join(b.text for b in msg.content if b.type == "text")
    body = {"model": model or "hermes-agent", "messages": [{"role": "system", "content": system}, {"role": "user", "content": user}]}
    with _http(p, "/chat/completions", body, timeout=300) as r:
        j = json.loads(r.read() or b"{}")
    try:
        return j["choices"][0]["message"]["content"] or ""
    except (KeyError, IndexError, TypeError):
        raise AiError(f"{p['name']} : réponse inattendue")


# ---------------------------------------------------------------- format OpenAI (et Hermes pour la liste et le rapport)

def _http(p, path, body=None, timeout=30):
    base = p["url"].rstrip("/") + ("/v1" if p["type"] == "hermes" else "")
    req = urllib.request.Request(base + path, data=json.dumps(body).encode() if body is not None else None)
    req.add_header("Content-Type", "application/json")
    req.add_header("User-Agent", "PVE-Hub")  # « Python-urllib » est bloqué par certains pare-feu (Cloudflare)
    if p.get("key"):
        req.add_header("Authorization", f"Bearer {p['key']}")
    try:
        return urllib.request.urlopen(req, timeout=timeout)
    except urllib.error.HTTPError as e:
        raise AiError(f"{p['name']} : {e.code} {_detail(e.read())}")
    except (urllib.error.URLError, OSError) as e:
        raise AiError(f"{p['name']} injoignable : {getattr(e, 'reason', e)}")


def _detail(raw):
    try:
        j = json.loads(raw)
        err = j.get("error") if isinstance(j, dict) else None
        msg = (err.get("message") if isinstance(err, dict) else err) or j.get("message") or j.get("detail")
        return str(msg or raw.decode(errors="replace"))[:200]
    except (ValueError, AttributeError):
        return raw.decode(errors="replace")[:200]


def _openai_turn(p, model, msgs, on_text, with_tools):
    body = {"model": model, "messages": msgs, "stream": True}
    if with_tools:
        body["tools"] = [{"type": "function", "function": {"name": TOOL_NAME, "description": TOOL_DESC, "parameters": SCHEMA}}]
    text, calls = "", []
    with _http(p, "/chat/completions", body, timeout=300) as r:
        for raw in r:
            line = raw.decode("utf-8", "replace").strip()
            if not line.startswith("data:"):
                continue
            data = line[5:].strip()
            if data == "[DONE]":
                break
            try:
                j = json.loads(data)
            except ValueError:
                continue
            if j.get("error"):
                raise AiError(f"{p['name']} : {_detail(data.encode())}")
            for ch in j.get("choices") or []:
                d = ch.get("delta") or {}
                if d.get("content"):
                    text += d["content"]
                    on_text(d["content"])
                for tc in d.get("tool_calls") or []:
                    i = tc.get("index")
                    if i is None:  # certains fournisseurs n'indexent pas : nouvel id = nouvel appel
                        i = len(calls) - 1 if calls and (not tc.get("id") or tc["id"] == calls[-1]["id"]) else len(calls)
                    while len(calls) <= i:
                        calls.append({"id": "", "name": "", "args": ""})
                    f = tc.get("function") or {}
                    calls[i]["id"] = tc.get("id") or calls[i]["id"]
                    calls[i]["name"] = f.get("name") or calls[i]["name"]
                    calls[i]["args"] += f.get("arguments") or ""
    for n, c in enumerate(calls):
        c["id"] = c["id"] or f"call_{n}"
    return text, calls


def _openai_loop(p, model, system, history, on_text, tool):
    msgs = [{"role": "system", "content": system}] + history
    for _ in range(MAX_CMDS + 5):
        text, calls = _openai_turn(p, model, msgs, on_text, tool is not None)
        if not calls or tool is None:
            return
        msgs.append({"role": "assistant", "content": text or None, "tool_calls": [
            {"id": c["id"], "type": "function", "function": {"name": c["name"], "arguments": c["args"] or "{}"}} for c in calls]})
        for c in calls:
            try:
                a = json.loads(c["args"] or "{}")
            except ValueError:
                a = None
            out = tool(a) if c["name"] == TOOL_NAME else f"Outil inconnu : {c['name']}"
            msgs.append({"role": "tool", "tool_call_id": c["id"], "content": out})
    on_text("\n\n⚠️ Enquête arrêtée : trop d'étapes.")


# ---------------------------------------------------------------- Claude (SDK officiel)

def _claude(p):
    if anthropic is None:
        raise AiError("Claude indisponible : la bibliothèque anthropic n'est pas installée (relance la mise à jour de PVE Hub)")
    return anthropic.Anthropic(api_key=p.get("key") or "", base_url=p["url"] or None, timeout=300, max_retries=2)


def _fallback(p, model):
    """Secours d'Anthropic si le modèle refuse (filtres de sécurité) : relance sur un autre modèle Claude."""
    if p.get("fallback", True) and model.startswith(FALLBACK_MODELS):
        return {"betas": ["server-side-fallback-2026-07-01"], "fallbacks": "default"}
    return {}


class _claude_errors:
    """Erreurs du SDK -> AiError lisible (de la plus précise à la plus large)."""
    def __init__(self, p):
        self.name = p["name"]

    def __enter__(self):
        return self

    def __exit__(self, typ, e, tb):
        if anthropic is None or e is None:
            return False
        if isinstance(e, anthropic.AuthenticationError):
            raise AiError(f"{self.name} : clé refusée (401)")
        if isinstance(e, anthropic.RateLimitError):
            raise AiError(f"{self.name} : trop de demandes, réessaie dans un moment (429)")
        if isinstance(e, anthropic.APIStatusError):
            raise AiError(f"{self.name} : {e.status_code} {str(e.message)[:200]}")
        if isinstance(e, anthropic.APIConnectionError):
            raise AiError(f"{self.name} injoignable : {e}")
        return False


def _claude_loop(p, model, system, history, on_text, tool):
    if history and history[0]["role"] != "user":  # une conversation de rapport commence par la réponse de l'IA
        history = [{"role": "user", "content": "(suite d'une conversation)"}] + history
    kw = {"model": model, "max_tokens": 64000, "system": system, "messages": list(history),
          "cache_control": {"type": "ephemeral"}, **_fallback(p, model)}
    if tool:
        kw["tools"] = [{"name": TOOL_NAME, "description": TOOL_DESC, "input_schema": SCHEMA, "eager_input_streaming": True}]
    c = _claude(p)
    for _ in range(MAX_CMDS + 5):
        try:
            with _claude_errors(p), c.beta.messages.stream(**kw) as s:
                for t in s.text_stream:
                    on_text(t)
                msg = s.get_final_message()
        except ValueError:  # entrée d'outil illisible (flux interrompu) : on relance ce tour
            continue
        if msg.stop_reason == "refusal":
            cat = getattr(msg.stop_details, "category", None)
            on_text(f"\n\n⚠️ {p['name']} a refusé de répondre" + (f" (catégorie : {cat})." if cat else "."))
            return
        uses = [b for b in msg.content if b.type == "tool_use"]
        if not uses:
            return
        if msg.stop_reason == "max_tokens":  # entrée d'outil coupée : jamais exécutée
            raise AiError(f"{p['name']} : réponse coupée (trop longue)")
        kw["messages"].append({"role": "assistant", "content": msg.content})
        kw["messages"].append({"role": "user", "content": [
            {"type": "tool_result", "tool_use_id": b.id, "content": tool(b.input) if b.name == TOOL_NAME else f"Outil inconnu : {b.name}"}
            for b in uses]})
    on_text("\n\n⚠️ Enquête arrêtée : trop d'étapes.")
