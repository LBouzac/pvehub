# App Android native — conception

Validée avec Ludov le 2026-12-03 (chat, deux parties approuvées).

## Pourquoi

PVE Hub a une version web et une app iPhone native (`ios/`, SwiftUI). Il manque une app Android native pour les
autres utilisateurs de PVE Hub (le dépôt est public) ; Ludov, lui, reste sur iPhone. Objectif : toutes les fonctions
de l'app iPhone, en parlant à l'API du serveur telle quelle (aucun changement serveur).

Critères de réussite : `android/` compile sur ce PC sans Android Studio, l'APK s'installe sur un téléphone Android 8+,
couvre tous les écrans de l'iPhone, et un README explique comment compiler, installer et publier.

## Décisions

| Sujet | Choix |
|---|---|
| Pour qui | d'autres utilisateurs de PVE Hub ; pas de téléphone Android chez Ludov → tests sur émulateur |
| Techno | Kotlin + Jetpack Compose (Material 3) |
| Compilation | comme Patate : Gradle 9.9.1, plugin Android 9.5.1, Java 21 (`~/.local/share/jdk/jdk-21.0.13+9`), SDK 36 (`~/Android/Sdk`) |
| Distribution | APK signé, publié dans les Releases GitHub par un workflow lancé à la main ; aussi compilable sur ce PC |
| Alertes | UnifiedPush via l'app ntfy : le serveur envoie déjà du Web Push chiffré (RFC 8291) |

Rejeté : vues Android classiques sans bibliothèque (deux fois plus de code pour 13 écrans) ; coquille WebView autour
de la version web (pas native, presque identique à l'installation depuis Chrome) ; FCM (projet Firebase et code
serveur en plus) ; vérification périodique du journal (15 min de retard au mieux) ; Play Store (compte, fiche,
relecture à chaque version : plus tard si besoin).

## Projet et compilation

- Dossier `android/` à côté de `ios/` : `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, wrapper
  Gradle, module `app/`. Kotlin intégré au plugin Android 9 ; plugin Compose de Kotlin.
- `applicationId` et `namespace` : `com.lbouzac.pvehub` (comme l'iPhone). Nom affiché « PVE Hub ».
  `minSdk 26`, `targetSdk`/`compileSdk 36`. Icône tirée de `ios/Resources/AppIcon.png`.
- `versionCode` : propriété Gradle `-PversionCode=N` (numéro du lancement du workflow), 1 par défaut en local.
- Bibliothèques : Compose (BOM, material3, activity-compose, icônes) et le connecteur UnifiedPush. Le reste vient
  d'Android : `HttpURLConnection` (réseau et SSE), `org.json` (JSON), Keystore (cookie), `Canvas` (graphiques).
  Pas d'OkHttp, Retrofit, Coil, bibliothèque de graphiques ni de navigation.
- Release : R8 (code et ressources réduits) pour un APK léger.

## Signature et GitHub

- Clé `android/pvehub-release.jks` + `android/keystore.properties`, créées sur ce PC, hors git (`.gitignore`),
  comme Patate. À garder en lieu sûr : sans elle, impossible d'installer une mise à jour par-dessus.
- Même clé dans les secrets du dépôt : `ANDROID_KEYSTORE` (fichier en base64), `ANDROID_KEYSTORE_PASSWORD`,
  `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD`. APK du PC et de GitHub s'installent l'un par-dessus l'autre.
- `.github/workflows/android.yml`, `workflow_dispatch` : Ubuntu, Java 21, `assembleRelease` signé avec
  `versionCode = run_number`, puis Release `android-N` avec `PVEHub-N.apk`. Les mises à jour du serveur viennent de
  `main` (pas des Releases) : aucune interférence.
- Les utilisateurs téléchargent l'APK depuis les Releases (lien dans le README), autorisent l'installation depuis
  cette source une fois. Pas de mise à jour automatique dans l'app.

## Code (miroir de `ios/Sources/PVEHub/`)

Un fichier Kotlin par fichier Swift, mêmes noms de fonctions quand c'est possible : une évolution d'un côté se
recopie facilement de l'autre. Paquet `com.lbouzac.pvehub`.

- `Logic.kt` : type `J` (accès JSON souple sur `org.json`, comme `J` en Swift : `str`, `num`, `opt`, `int`, `bool`,
  `arr`, `id`…), formats (`fb`, `pct`, `up`, dates en français), `cronFr`, `scheduleFr`, `bkParse`, `bkWho`, `uaName`,
  `withScheme`, `splitMessage`, `lxcGrants`. Sans dépendance Android : testé en JUnit (`./gradlew test`), portage de
  `ios/Checks/main.swift`.
- `Core.kt` : `Session` (cookie chiffré), `API` (requêtes JSON, cookie `pvehub` posé à la main, User-Agent
  `PVEHub-Android (modèle; Android x)`, 401 → écran de connexion, 90 s de délai, flux SSE ligne par ligne),
  boîtes de dialogue (confirmer, choix, petit formulaire), toasts, petits composants (barres, pastilles, icônes).
- `Hub.kt` : état partagé (états Compose dans un objet unique, comme `Hub.shared`) : vue d'ensemble toutes les 5 s
  quand l'app est à l'écran (pause en arrière-plan), maintenance toutes les 5 min, version toutes les heures ; actions
  sur les machines et suivi des tâches Proxmox ; horaires ; apps ; store ; mise à jour de PVE Hub ; liens
  (`maint`, `g=lxc/101`, `chat=…`, `journal=…`…).
- Écrans : `App.kt` (activité, connexion, onglets), `ServerView.kt`, `GuestsView.kt` (liste, fiche, ressources,
  snapshots, sauvegardes), `SchedView.kt`, `AppsView.kt` (Apps et Store), `ExecView.kt` (commandes et crontab),
  `MaintView.kt` (maintenance et journal), `ChatView.kt` (modèle du chat, fil, conversations, autorisations),
  `AssistantView.kt` (Réglages → Assistant, sélecteur fournisseur/modèle), `SettingsView.kt`.
- `Push.kt` : service UnifiedPush.
- Données gardées sur l'appareil (préférences Android, comme `UserDefaults`) : adresse du serveur, apparence,
  dernières apps, tâches du store, historique des commandes. Le cookie : seulement via `Session`.

## Écrans et navigation

- Onglets en bas : Serveur, Machines, Apps, Commandes, et Assistant si `hermes` est vrai dans la vue d'ensemble.
- En haut : point « en direct / hors ligne » et roue des Réglages (pastille rouge si une mise à jour de PVE Hub
  existe). Réglages en plein écran.
- Chaque onglet a sa pile d'écrans (`Route` : fiche machine, maintenance, journal, horaires, store, conversations),
  gérée à la main ; le bouton retour d'Android remonte d'un écran.
- Apparence : clair / sombre / auto et couleurs d'accent de l'iPhone (Réglages → Apparence).
- Graphiques (Serveur, fiche machine) : courbe et aire dessinées sur `Canvas`, périodes 1 h / 24 h / 7 j / 30 j.

## Assistant

Comme l'iPhone : `POST /api/chat` (`messages`, `conv`, `provider`, `model`), puis `GET /api/chat/stream?run=…` en SSE
(une ligne `data:` JSON par événement) ; reprise des réponses en cours au retour dans l'app ; enregistrement par
`/api/chats/save` avec `ai` ; badge `by` sur les réponses. Pour les réponses des fournisseurs directs (`run_id` en
`pvh_…`) : carte d'accord pour chaque commande, choix `once` / `session` / `deny`, `session` affiché « Pour cette
conversation » (`/api/chat/approval`). Blocs d'action ```` ```pvehub ```` validés d'un tap, accords LXC,
conversations, rapport du matin. Réglages → Assistant : interrupteur, fournisseurs (`/api/assistant/provider`,
`/api/assistant/provider/delete`, Tester via `/api/assistant/models`), choix par défaut et du rapport du matin
(`/api/assistant/settings`).

## Alertes (UnifiedPush)

- Après connexion : autorisation des notifications (Android 13+), puis inscription UnifiedPush auprès du
  distributeur installé (ntfy), avec la clé VAPID publique du serveur (`GET /api/push` → `key`).
- Nouvelle adresse → `POST /api/push/subscribe` avec `{"subscription": {"endpoint", "keys": {"p256dh", "auth"}},
  "name": nom de l'appareil}`, le format d'un navigateur. Le connecteur génère les clés et déchiffre les messages.
- Message `{title, body, url, tag}` → notification (canal « Alertes ») ; même `tag` = remplace la précédente ;
  toucher → `Hub.openLink(url)`.
- Réglages → Notifications : état (abonné, ntfy absent, refusé), bouton pour installer ntfy, bouton Tester
  (`/api/push/test`). Déconnexion : `/api/push/unsubscribe` puis désinscription UnifiedPush.
- Le conteneur doit joindre Internet (déjà vrai pour les alertes web). ntfy.sh par défaut : il ne voit que des
  messages chiffrés. Adresse ntfy en `http` (ntfy auto-hébergé sans TLS) : refusée par le serveur, message clair.

## Sécurité

- Cookie `pvehub` chiffré (AES-GCM) avec une clé du Keystore Android, jamais exportable ; `allowBackup=false` :
  rien ne part dans les sauvegardes Google. Mot de passe jamais enregistré.
- `http://` autorisé (comme `NSAllowsArbitraryLoads` sur iPhone) : usage courant sur le réseau local ; Tailscale
  (`https`) recommandé dans le README.
- Clés des fournisseurs d'IA : envoyées au serveur, jamais gardées ni réaffichées sur le téléphone.

## Erreurs

Mêmes messages que l'iPhone, en toasts. 401 → écran de connexion. Serveur injoignable → « hors ligne » en haut,
nouvel essai toutes les 5 s. Tâches Proxmox suivies jusqu'au bout avec ✅ / ❌.

## Tests

- JUnit sur `Logic.kt` (portage de `ios/Checks/main.swift`) : `./gradlew test`.
- Émulateur Android (image système x86_64 API 36, KVM) : l'APK installé, chaque écran parcouru, captures d'écran.
  Serveur : le vrai `app/server.py` lancé sur ce PC avec les appels à Proxmox simulés (comme `test_server.py`),
  outil jetable hors du dépôt ; mot de passe de test.
- Assistant : fournisseur au format OpenAI pointé vers un faux point d'accès local qui répond en flux et demande une
  commande, pour vérifier le direct et les cartes d'accord.
- Facultatif, en fin de parcours : Ludov connecte l'émulateur à son vrai serveur en tapant lui-même son mot de passe.
- Le workflow GitHub ne se vérifie qu'une fois les secrets posés par Ludov.

## Hors périmètre

« Quoi de neuf » et fonds teinté/contrasté de la version web (absents de l'iPhone aussi) ; mise à jour automatique de
l'APK ; mise en page tablette (l'app y tourne avec la mise en page téléphone) ; Play Store.

## Risques

- Google annonce l'obligation progressive, pays par pays, que les APK installés hors Play Store viennent de
  développeurs inscrits. Si elle arrive en France, Ludov devra peut-être s'inscrire.
- Sans ntfy (ou un autre distributeur UnifiedPush) installé, pas d'alertes sur Android ; la version web installée
  depuis Chrome reste possible.
- Pas de téléphone Android réel pour les tests : l'émulateur couvre l'essentiel, pas les particularités de marques
  (économie de batterie agressive de certains fabricants, qui peut retarder ntfy).
