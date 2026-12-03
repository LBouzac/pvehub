# Assistant multi-fournisseurs — conception

Validée avec Ludov le 2026-12-03 (chat, trois parties approuvées).

## Pourquoi

Après une coupure de courant, Hermes n'était plus joignable et PVE Hub perdait son assistant. Objectif : brancher
directement d'autres IA (Claude, DeepSeek, Mistral, Qwen, OpenAI, Gemini, OpenRouter, Ollama…) en plus de Hermes,
choisir fournisseur et modèle par conversation, et laisser l'IA **enquêter seule** sur le serveur en lançant des
commandes, **chaque commande soumise à l'accord de l'utilisateur**. Critères : le plus large possible, rapide, sûr.

## Décisions

| Sujet | Choix |
|---|---|
| Capacité | B : l'IA lance elle-même des commandes de diagnostic (outil unique `run_command`) |
| Validation | A : toujours demander — Autoriser / Pour cette conversation / Refuser |
| Fournisseurs | plusieurs enregistrés, clé par fournisseur |
| Choix du modèle | dans le chat, par conversation ; défaut + rapport du matin dans Réglages |
| iPhone | complet dès le départ (sélecteur + réglages) |
| Approche | SDK officiel `anthropic` pour Claude ; format OpenAI (`/chat/completions`, urllib) pour les autres ; Hermes inchangé (API « runs ») |

Rejeté : relais LiteLLM (service de plus à faire redémarrer après une coupure, Claude via shim) ; tout en urllib
pour Claude (pas la méthode recommandée par Anthropic, dérive d'API à notre charge).
Managed Agents écarté : la boucle doit être commune à tous les fournisseurs et les commandes tournent sur l'hôte
du réseau local, validées dans l'app.

## Architecture

- `app/assistant.py` (nouveau) : préréglages, appels aux fournisseurs (liste des modèles, tour de conversation
  en flux, réponse simple pour le rapport), boucle d'enquête. Ne connaît ni HTTP serveur ni fichiers : `server.py`
  lui passe ses fonctions (émettre un événement, demander l'accord, lancer la commande).
- `app/server.py` : stockage `data/assistant.json`, routes `/api/assistant*`, `/api/chat` étendu
  (`provider`, `model`), accords locaux, rapport du matin, Journal.
- Types de fournisseur : `hermes` (comme aujourd'hui), `anthropic` (SDK), `openai` (format OpenAI, adresse pré-remplie
  selon le préréglage ou libre).
- Modèles : demandés au fournisseur (`/v1/models`), gardés 10 min ; saisie libre possible. Hermes : pas de choix.
- Boucle : texte en flux → `message.delta` ; appel `run_command {target: host|lxc|qemu, vmid, command, reason}` →
  `approval.request` (choix `once`/`session`/`deny`) → commande lancée avec le code de l'onglet Commandes →
  sortie renvoyée à l'IA → on recommence. Fin → `run.completed`. Mêmes événements que Hermes : affichage web et
  iOS inchangés. Les réponses tournent en arrière-plan (l'app peut se fermer), notifications comme aujourd'hui.
- Conversation : retient `provider` et `model`. Rapport du matin : fournisseur/modèle de Réglages, sans outil.
- Migration : `HERMES_URL`/`HERMES_KEY` de `.env` deviennent un fournisseur « Hermes » au premier démarrage ;
  l'interrupteur `hermes` d'`app.json` devient l'interrupteur « Assistant ». La clé `hermes` reste dans la vue
  d'ensemble pour les apps iOS pas encore mises à jour.

## Écrans (web et iOS)

- Réglages → Assistant : interrupteur ; liste des fournisseurs (état ✓/⚠️) ; fiche : type, adresse, clé (jamais
  réaffichée, « ••••a3F9 », vide = garder), Tester, Supprimer ; « Nouvelles conversations » et « Rapport du matin »
  (fournisseur + modèle, ou Sans IA).
- Chat : onglet « Assistant », bouton « Claude · Opus 5.5 ▾ » (fournisseur puis modèle, recherche) ; carte
  d'autorisation avec l'endroit, la commande, la raison ; la commande lancée apparaît dans le fil avec son code.
  Noms des notifications et boutons selon le fournisseur (« Demander à l'assistant »).

## Sécurité

- Clés dans `data/assistant.json` (0600), jamais renvoyées ; changer l'adresse d'un fournisseur exige de retaper
  la clé ; adresses `http`/`https` seulement.
- Accord lié à une demande précise ; « Pour cette conversation » : ce chat seulement, oublié au redémarrage,
  avertissement sous le bouton (risque d'injection par un journal lu par l'IA).
- Limites : 60 s par commande, 25 commandes par message, 8 000 derniers caractères, 15 min sans réponse = refus.
- Secrets masqués (`PASSWORD=`, `TOKEN=`, `SECRET=`, `…KEY=`, clés privées) avant envoi à l'IA — au mieux.
- Journal : chaque commande (endroit, commande, assistant).
- Section Commandes désactivée → pas d'outil (l'IA discute et propose seulement).
- Claude : refus affiché clairement ; secours `fallbacks: "default"` (en-tête `server-side-fallback-2026-07-01`)
  activé par défaut, désactivable par fournisseur, envoyé seulement aux modèles qui l'acceptent.
- `anthropic` épinglé (2.16.0), installé dans `/opt/pvehub/lib` ; absent → seul Claude indisponible.

## Tests

`app/test_server.py`, faux fournisseurs HTTP locaux (sans clé ni frais) : enquête complète format OpenAI et Claude,
refus, accord de conversation, limites, masquage, clés jamais renvoyées, clé exigée au changement d'adresse,
migration Hermes. iOS : compilation (xtool / Mac GitHub). Essai réel avec une vraie clé seulement avec l'accord de
Ludov.
