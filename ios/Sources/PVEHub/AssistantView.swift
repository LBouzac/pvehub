import SwiftUI

// MARK: - Assistant : fournisseurs (Hermes, Claude, format OpenAI) et modèle de chaque conversation
struct AiChoice: Equatable {
    var provider: String
    var model: String
    var json: [String: Any] { ["provider": provider, "model": model] }
}

/// Ordre d'affichage des préréglages (le serveur les envoie dans un objet JSON, sans ordre garanti)
private let PRESET_ORDER = ["claude", "openai", "gemini", "deepseek", "mistral", "qwen", "openrouter", "ollama", "hermes", "custom"]

extension Hub {
    var aiProviders: [J] { ai?.providers.arr ?? [] }
    func aiProvider(_ id: String?) -> J? { aiProviders.first { $0.id == id } }
    /// {provider, model} venu du serveur : nil si absent ou si le fournisseur a été supprimé
    func aiChoice(_ j: J) -> AiChoice? {
        aiProvider(j.provider.str) == nil ? nil : AiChoice(provider: j.provider.str, model: j.model.str)
    }
    func aiLabel(_ c: AiChoice?) -> String {
        guard let c, let p = aiProvider(c.provider) else { return "Choisir un assistant" }
        return p.name.str + (c.model.isEmpty ? "" : " · " + c.model)
    }
    func loadAi() async { if let a = try? await API.shared.get("/api/assistant") { ai = a } }
    /// Demande la liste des modèles au fournisseur (sans le cache du serveur) : ça répond ou l'erreur exacte
    func testAi(_ id: String) async {
        do {
            let n = try await API.shared.get("/api/assistant/models", ["id": id, "fresh": "1"]).models.arr.count
            toast("✅ Ça répond" + (n > 0 ? " (\(plural(n, "modèle")))" : ""))
        } catch { toast("⚠️ " + error.localizedDescription, seconds: 8) }
    }
}

/// Fournisseur puis modèle (liste du fournisseur, recherche, ou nom saisi). allowNone : « Sans IA » (rapport du matin).
struct AiPicker: View {
    @EnvironmentObject var hub: Hub
    @Environment(\.dismiss) private var dismiss
    let current: AiChoice?
    var allowNone = false
    let onPick: (AiChoice?) -> Void

    var body: some View {
        NavigationStack {
            List {
                if allowNone {
                    Button { onPick(nil); dismiss() } label: { row("Sans IA (rapport factuel)", current == nil ? "✓" : "") }
                }
                ForEach(hub.aiProviders) { p in
                    let mark = mark(p)
                    if p.type.str == "hermes" {  // Hermes choisit son modèle lui-même
                        Button { onPick(AiChoice(provider: p.id, model: "")); dismiss() } label: { row(p.name.str, mark) }
                    } else {
                        NavigationLink {
                            ModelList(provider: p, current: current) { onPick($0); dismiss() }
                        } label: { row(p.name.str, mark) }
                    }
                }
                if hub.aiProviders.isEmpty {
                    Text("Aucun fournisseur : ajoute-en un dans Réglages → Assistant.").foregroundStyle(.secondary)
                }
            }
            .navigationTitle("Assistant")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } } }
        }
    }

    private func mark(_ p: J) -> String {
        guard let c = current, c.provider == p.id else { return "" }
        return c.model.isEmpty ? "✓" : c.model
    }

    private func row(_ title: String, _ value: String) -> some View {
        HStack {
            Text(title).foregroundStyle(.primary)
            Spacer()
            Text(value).foregroundStyle(.secondary).lineLimit(1)
        }
    }
}

private struct ModelList: View {
    let provider: J
    let current: AiChoice?
    let onPick: (AiChoice) -> Void
    @State private var models: [String]?
    @State private var err: String?
    @State private var q = ""

    private var filtered: [String] {
        let l = q.trimmed.lowercased()
        return Array((models ?? []).filter { l.isEmpty || $0.lowercased().contains(l) }.prefix(300))
    }

    var body: some View {
        List {
            let typed = q.trimmed
            if !typed.isEmpty && !(models ?? []).contains(typed) {
                Button("Utiliser « \(typed) »") { onPick(AiChoice(provider: provider.id, model: typed)) }
            }
            if let err {
                Text("⚠️ \(err) — tu peux saisir le nom du modèle.").font(.subheadline).foregroundStyle(.secondary)
            } else if models == nil {
                ProgressView().frame(maxWidth: .infinity)
            }
            ForEach(filtered, id: \.self) { m in
                Button { onPick(AiChoice(provider: provider.id, model: m)) } label: {
                    HStack {
                        Text(m).foregroundStyle(.primary).lineLimit(1)
                        Spacer()
                        if current == AiChoice(provider: provider.id, model: m) { Image(systemName: "checkmark") }
                    }
                }
            }
        }
        .navigationTitle(provider.name.str)
        .searchable(text: $q, prompt: "Rechercher ou saisir un modèle")
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .task {
            do { models = try await API.shared.get("/api/assistant/models", ["id": provider.id]).models.strs }
            catch { err = error.localizedDescription }
        }
    }
}

/// Fiche d'un fournisseur : la clé n'est jamais réaffichée (seule sa fin), vide = garder l'actuelle
struct ProviderSheet: View {
    @EnvironmentObject var hub: Hub
    @Environment(\.dismiss) private var dismiss
    let provider: J?
    @State private var preset = "claude"
    @State private var name = ""
    @State private var url = ""
    @State private var key = ""
    @State private var fallback = true
    @State private var saving = false

    private var presets: J { hub.ai?.presets ?? J(nil) }
    private var pr: J { presets[preset] }

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Picker("Type", selection: $preset) {
                        ForEach(PRESET_ORDER.filter { !presets[$0].isNil }, id: \.self) { Text(presets[$0].name.str).tag($0) }
                    }
                    .disabled(provider != nil)
                    LabeledContent("Nom") { TextField("Nom", text: $name).multilineTextAlignment(.trailing) }
                    LabeledContent("Adresse") {
                        TextField(pr.hint.str.isEmpty ? "https://…" : pr.hint.str, text: $url)
                            .multilineTextAlignment(.trailing).keyboardType(.URL).textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    LabeledContent("Clé") {
                        SecureField(keyHint, text: $key)
                            .multilineTextAlignment(.trailing).textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    if pr.type.str == "anthropic" {
                        Toggle(isOn: $fallback) {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Secours si refus")
                                Text("Anthropic relance sur un autre modèle Claude").font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                    }
                } footer: { Text(footer) }
                if let p = provider {
                    Section {
                        Button("Tester") { Task { await hub.testAi(p.id) } }
                        Button("Supprimer", role: .destructive) { Task { await delete(p) } }
                    }
                }
            }
            .navigationTitle(provider?.name.str ?? "Fournisseur")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button("Annuler") { dismiss() } }
                ToolbarItem(placement: .confirmationAction) { Button("OK") { Task { await save() } }.disabled(saving) }
            }
            .onAppear {
                if let p = provider {
                    preset = p.preset.str; name = p.name.str; url = p.url.str; fallback = p.fallback.isNil || p.fallback.bool
                } else { name = pr.name.str; url = pr.url.str }
            }
            .onChange(of: preset) { _, p in
                if provider == nil { name = presets[p].name.str; url = presets[p].url.str }
            }
        }
    }

    private var keyHint: String {
        if let k = provider?.key.str, !k.isEmpty { return k }
        return preset == "ollama" ? "facultative" : "colle ta clé"
    }

    private var footer: String {
        var t = provider?.key.str.isEmpty == false ? "Laisse la clé vide pour garder l'actuelle. Si tu changes l'adresse, retape la clé."
                                                   : "La clé reste sur ton serveur PVE Hub et n'est jamais réaffichée."
        if pr.type.str == "anthropic" && !(hub.ai?.claude.bool ?? true) { t += "\n⚠️ Bibliothèque de Claude absente : relance la mise à jour de PVE Hub." }
        return t
    }

    private func save() async {
        saving = true
        defer { saving = false }
        let u = url.trimmed
        var body: [String: Any] = ["preset": preset, "name": name.trimmed, "url": u.isEmpty ? "" : withScheme(u), "key": key.trimmed, "fallback": fallback]
        if let p = provider { body["id"] = p.id }
        do {
            let r = try await API.shared.post("/api/assistant/provider", body)
            hub.ai = r
            dismiss()
            await hub.testAi(r["id"].str)
            await hub.refresh()
        } catch { hub.fail(error, seconds: 6) }
    }

    private func delete(_ p: J) async {
        guard await Dialog.confirm("Supprimer \(p.name.str) ?", "Sa clé est effacée du serveur. Tes conversations sont gardées.", "Supprimer", danger: true) else { return }
        do {
            hub.ai = try await API.shared.post("/api/assistant/provider/delete", ["id": p.id])
            dismiss()
            await hub.refresh()
        } catch { hub.fail(error) }
    }
}

/// Réglages → Assistant : interrupteur, fournisseurs (avec leur état), choix par défaut et rapport du matin
struct AssistantSection: View {
    @EnvironmentObject var hub: Hub
    @State private var editing: ProviderRef?
    @State private var picking: PickRef?
    @State private var status: [String: String] = [:]

    private struct ProviderRef: Identifiable { let id = UUID(); let p: J? }
    private struct PickRef: Identifiable { let id: String }

    var body: some View {
        let providers = hub.aiProviders
        Section {
            Toggle(isOn: Binding(get: { hub.hermes }, set: { v in Task { await setEnabled(v) } })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Assistant")
                    Text(providers.isEmpty ? "Ajoute un fournisseur ci-dessous" : "Onglet, « Demander à l'assistant », rapport rédigé")
                        .font(.subheadline).foregroundStyle(.secondary)
                }
            }
            .disabled(providers.isEmpty) // avant les .sheet : posé après, il désactiverait aussi la fiche
            // sur une seule ligne : posés sur une Section, ils s'appliqueraient à chaque ligne (fiche ouverte puis refermée aussitôt)
            .sheet(item: $editing, onDismiss: { Task { await check() } }) { ProviderSheet(provider: $0.p) }
            .sheet(item: $picking) { k in
                AiPicker(current: hub.aiChoice(hub.ai?[k.id] ?? J(nil)), allowNone: k.id == "report") { c in Task { await setChoice(k.id, c) } }
            }
            .task { await hub.loadAi(); await check() }
        } header: { Text("Assistant") }
        Section {
            ForEach(providers) { p in
                Button { editing = ProviderRef(p: p) } label: {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(p.name.str).foregroundStyle(.primary)
                        Text(status[p.id] ?? "Vérification…").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
            Button("Ajouter un fournisseur") { editing = ProviderRef(p: nil) }
        } header: { Text("Fournisseurs") } footer: {
            if providers.isEmpty { Text(privacy) }
        }
        if !providers.isEmpty, let a = hub.ai {
            Section {
                Button { picking = PickRef(id: "default") } label: {
                    LabeledContent("Nouvelles conversations", value: hub.aiLabel(hub.aiChoice(a.default))).foregroundStyle(.primary)
                }
                Button { picking = PickRef(id: "report") } label: {
                    LabeledContent("Rapport du matin", value: a.report.isNil ? "Sans IA" : hub.aiLabel(hub.aiChoice(a.report))).foregroundStyle(.primary)
                }
            } footer: { Text(privacy) }
        }
    }

    private var privacy: String {
        ((hub.ai?.exec.bool ?? false) ? "L'assistant peut lancer des commandes pour enquêter : chacune attend ton accord."
                                      : "Section Commandes désactivée : l'assistant discute et propose, sans rien lancer.")
            + " Avec un fournisseur en ligne, la sortie des commandes que tu autorises part chez lui ; avec Ollama, rien ne sort de chez toi."
    }

    /// État de chaque fournisseur : la liste de ses modèles (gardée 10 min par le serveur)
    private func check() async {
        await withTaskGroup(of: (String, String).self) { g in
            for p in hub.aiProviders {
                g.addTask {
                    do {
                        let n = try await API.shared.get("/api/assistant/models", ["id": p.id]).models.arr.count
                        return (p.id, p.type.str == "hermes" ? "✓ Joignable" : "✓ " + plural(n, "modèle"))
                    } catch { return (p.id, "⚠️ " + error.localizedDescription) }
                }
            }
            for await (id, s) in g { status[id] = s }
        }
    }

    private func setEnabled(_ v: Bool) async {
        do {
            let r = try await API.shared.post("/api/settings", ["hermes": v])
            var o = hub.ov?.dict ?? [:]
            o["hermes"] = r.hermes.bool
            hub.ov = J(o)
            if !r.hermes.bool && hub.tab == .chat { hub.tab = .server }
        } catch { hub.fail(error) }
    }

    private func setChoice(_ k: String, _ c: AiChoice?) async {
        do { hub.ai = try await API.shared.post("/api/assistant/settings", [k: c.map { $0.json } ?? NSNull()]) } catch { hub.fail(error) }
    }
}

/// Libellé puis icône : « Claude · claude-opus-5-5 ⌄ »
struct TrailingIcon: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 4) { configuration.title; configuration.icon.imageScale(.small) }
    }
}
