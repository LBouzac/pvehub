# App Android native — plan d'implémentation

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** une app Android native (`android/`) qui reprend toutes les fonctions de l'app iPhone (`ios/`) et parle à
l'API de PVE Hub telle quelle.

**Architecture:** portage fichier par fichier de `ios/Sources/PVEHub/*.swift` en Kotlin + Jetpack Compose. La logique
pure (`Logic.kt`) est testée en JUnit ; le réseau passe par `HttpURLConnection`, le JSON par `org.json` lu à travers
un type `J` souple ; l'état partagé vit dans un objet `Hub` en états Compose ; les alertes arrivent par UnifiedPush.

**Tech Stack:** Kotlin 2.5.0, Android Gradle Plugin 9.5.1 (Kotlin intégré), Gradle 9.9.1, Java 21, Compose BOM
2026.12.00 (material3 1.5.0, material-icons-extended 1.7.8), activity-compose 1.13.0, UnifiedPush connector 3.3.6,
JUnit 4 + `org.json:json` pour les tests JVM.

**Spec:** `docs/superpowers/specs/2026-12-03-android-native-design.md`

## Global Constraints

- `applicationId`/`namespace` `com.lbouzac.pvehub`, nom « PVE Hub », `minSdk 26`, `compileSdk`/`targetSdk 36`.
- Aucun changement côté serveur (`app/`).
- Interface en français, tutoiement, mêmes textes que l'app iPhone (copier les chaînes des fichiers Swift).
- Bibliothèques : Compose, activity-compose, UnifiedPush connector ; rien d'autre en `implementation`.
- Cookie `pvehub` seulement via `Session` (AES-GCM, clé Keystore) ; `allowBackup=false` ; mot de passe jamais stocké.
- `http://` autorisé (`usesCleartextTraffic`).
- Compilation : `JAVA_HOME=~/.local/share/jdk/jdk-21.0.13+9 ANDROID_HOME=~/Android/Sdk ./gradlew …` depuis `android/`.
- Clé de signature et `keystore.properties` jamais dans git.

## Review Focus

- Serveur injoignable ou session expirée pendant un usage normal : « hors ligne » en haut, retour à la connexion sur
  401, jamais de plantage (tests : `APIError` sur réponse non JSON, `J` sur `null`/types inattendus — Task 2).
- Nombres Proxmox renvoyés en texte, champs absents ou `null` : chaque écran affiche une valeur vide plutôt que de
  planter (tests `J` — Task 2).
- Rotation de l'écran ou retour d'arrière-plan pendant une réponse de l'assistant : la réponse reprend, rien n'est
  perdu (état dans `Hub`/`ChatModel`, pas dans les écrans ; reprise `resumeRuns` — Task 8, vérifiée sur émulateur).
- Bouton retour d'Android : remonte d'un écran ou ferme la feuille ouverte, ne quitte pas l'app par surprise
  (vérifié sur émulateur — Task 4).
- Adresse de serveur saisie sans `http://`, avec `/` final ou des espaces : normalisée comme sur iPhone (tests
  `withScheme` — Task 2).

---

### Task 1: Projet Gradle qui compile un APK vide

**Files:**
- Create: `android/settings.gradle.kts`, `android/build.gradle.kts`, `android/gradle.properties`,
  `android/gradle/wrapper/*`, `android/gradlew`, `android/app/build.gradle.kts`,
  `android/app/src/main/AndroidManifest.xml`, `android/app/src/main/res/mipmap-*/ic_launcher.png`,
  `android/app/src/main/res/values/strings.xml`, `android/app/src/main/java/com/lbouzac/pvehub/App.kt`,
  `android/.gitignore`
- Modify: rien

**Interfaces:**
- Produces: `MainActivity` (ComponentActivity, `setContent { … }`), tâche `assembleDebug`/`assembleRelease`,
  propriété `-PversionCode`.

- [x] **Step 1:** wrapper Gradle copié de `~/Projets/patate/mobile/android` (`gradlew`, `gradle/wrapper/`, 9.9.1).
- [x] **Step 2:** `settings.gradle.kts` :

```kotlin
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = "PVEHub"
include(":app")
```

`build.gradle.kts` :

```kotlin
plugins {
    id("com.android.application") version "9.5.1" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}
```

- [x] **Step 3:** `app/build.gradle.kts` : plugins `com.android.application` + `org.jetbrains.kotlin.plugin.compose` ;
  `android { namespace; compileSdk = 36; defaultConfig { applicationId; minSdk 26; targetSdk 36; versionCode =
  (findProperty("versionCode") ?: "1").toString().toInt(); versionName = "1.0" }; buildFeatures { compose = true };
  signingConfigs depuis keystore.properties s'il existe (comme Patate); release { isMinifyEnabled = true;
  isShrinkResources = true; proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt")) } }` ;
  dépendances `platform("androidx.compose:compose-bom:2026.12.00")`, `androidx.compose.material3:material3`,
  `androidx.compose.material:material-icons-extended`, `androidx.activity:activity-compose:1.13.0`,
  `org.unifiedpush.android:connector:3.3.6`, `testImplementation("junit:junit:4.13.2")`,
  `testImplementation("org.json:json:20250517")`.
- [x] **Step 4:** manifeste : `INTERNET`, `POST_NOTIFICATIONS`, `allowBackup="false"`,
  `usesCleartextTraffic="true"`, `MainActivity` exportée (LAUNCHER), `windowSoftInputMode="adjustResize"`,
  thème `android:Theme.Material.NoActionBar`.
- [x] **Step 5:** icônes : `magick ios/Resources/AppIcon.png -resize 48/72/96/144/192` vers `mipmap-mdpi…xxxhdpi`.
- [x] **Step 6:** `App.kt` minimal (`Text("PVE Hub")`), `./gradlew assembleDebug` → BUILD SUCCESSFUL.
- [x] **Step 7:** `.gitignore` : `build/`, `.gradle/`, `local.properties`, `keystore.properties`, `*.jks`.

### Task 2: `Logic.kt` et ses tests (portage de `Logic.swift` + `Checks/main.swift`)

**Files:**
- Create: `android/app/src/main/java/com/lbouzac/pvehub/Logic.kt`
- Test: `android/app/src/test/java/com/lbouzac/pvehub/LogicTest.kt`

**Interfaces:**
- Produces :
  - `class J(raw: Any?)` : `operator fun get(k: String): J`, `val str: String`, `val num: Double`, `val opt: Double?`,
    `val int: Int`, `val bool: Boolean`, `val arr: List<J>`, `val strs: List<String>`, `val dict: Map<String, Any?>`,
    `val isNil: Boolean`, `val id: String`, `val v: Any?` ; `fun J.Companion.parse(text: String): J`.
  - `fun jsonOf(m: Map<String, Any?>): JSONObject` (null → `JSONObject.NULL`, listes → `JSONArray`, `J` → sa valeur).
  - `fb(Double)`, `pct(Double, Double)`, `up(Double)`, `kind(String)`, `p0(Double)`, `STATUS`, `whenTs(Double)`,
    `hm(Double)`, `fullWhen(Double)`, `ago(Double)`, `dayLabel(Double)`, `plural(Int, String)`,
    `withScheme(String)`, `String.capitalizedFirst()`, `cronFr(String): String?`, `scheduleFr(String)`,
    `bkWho(J)`, `bkParse(String): Pair<String, String>?`, `uaName(String)`, `ACTION_RE: Regex`,
    `lxcGrants(String): List<String>`, `splitMessage(String): List<Pair<String?, String>>`.
- [x] **Step 1:** porter chaque assertion de `ios/Checks/main.swift` en `@Test` dans `LogicTest.kt`, plus :
  `J(null).str == ""`, `J.parse("""{"a":"12"}""")["a"].num == 12.0`, `J.parse("[1]")["x"].isNil`,
  `J.parse("""{"n":1.0}""")["n"].str == "1"`, `withScheme("192.168.1.2:8080") == "http://192.168.1.2:8080"`,
  `withScheme("HTTPS://x") == "HTTPS://x"`.
- [x] **Step 2:** `./gradlew test` → échec (symboles absents).
- [x] **Step 3:** porter `Logic.swift` (même comportement : nombres entiers affichés sans `.0`, `Locale.FRENCH`,
  `java.time` pour les dates).
- [x] **Step 4:** `./gradlew test` → tout passe.

### Task 3: `Core.kt` — session, API, SSE, dialogues, toasts, composants

**Files:**
- Create: `android/app/src/main/java/com/lbouzac/pvehub/Core.kt`

**Interfaces:**
- Consumes : `J`, `jsonOf`.
- Produces :
  - `object Session { fun init(ctx: Context); fun get(): String?; fun set(v: String?) }` (AES/GCM/NoPadding, clé
    `pvehub-session` dans `AndroidKeyStore`, chiffré en base64 dans les préférences `pvehub`).
  - `val prefs: SharedPreferences` (initialisé dans `MainActivity`/`Application`).
  - `class APIError(message: String) : Exception(message)`.
  - `object API { var server: String; var onUnauthorized: () -> Unit; suspend fun get(path: String, q: Map<String,
    String> = emptyMap()): J; suspend fun post(path: String, body: Map<String, Any?> = emptyMap()): J; suspend fun
    stream(path: String, q: Map<String, String>, onData: suspend (String) -> Unit): Int }` — `stream` appelle
    `onData` pour chaque ligne `data:` et renvoie le code HTTP ; délai 90 s ; `Set-Cookie: pvehub=…` → `Session.set`.
  - `object Dialog { suspend fun actions(title: String?, message: String?, buttons: List<Pair<String, Boolean>>): Int;
    suspend fun confirm(title: String, message: String? = null, label: String = "Confirmer", danger: Boolean = false):
    Boolean; data class Field(val placeholder: String, val value: String = "", val secure: Boolean = false,
    val keyboard: KeyboardType = KeyboardType.Text); suspend fun form(title: String, message: String?,
    fields: List<Field>, ok: String = "OK"): List<String>? }` + `@Composable fun DialogHost()`.
  - `@Composable fun ToastHost()`, `fun copyText(t: String)`.
  - Composants : `IconBox(icon: ImageVector, color: Color)`, `UsageBar(value: Double)`, `StatusDot(status: String)`,
    `MeterRow(title, detail, value, icon?, color)`, `Pill(text, color?, fg?)`, `LoadingRow(text)`,
    `SectionHeader(text)`, `Group { … }` (carte de section façon liste iOS), `FullSheet(title, onDismiss,
    actions, content)` (plein écran avec barre « Annuler / action »).
- [x] **Step 1:** écrire `Core.kt` en portant `Core.swift` (mêmes messages d'erreur : « Adresse du serveur invalide »,
  « Non connecté », message `error` du JSON sinon statut HTTP).
- [x] **Step 2:** `./gradlew assembleDebug` → compile.

### Task 4: `Hub.kt` + `App.kt` — état, connexion, onglets, navigation, rafraîchissement

**Files:**
- Create: `android/app/src/main/java/com/lbouzac/pvehub/Hub.kt`
- Modify: `android/app/src/main/java/com/lbouzac/pvehub/App.kt`

**Interfaces:**
- Consumes : Task 2-3.
- Produces :
  - `enum class Tab { Server, Guests, Apps, Exec, Chat }` ; `sealed interface Route { data class Guest(val id:
    String); data object Maint; data class Journal(val filter: String); data object Sched; data object Store;
    data object Chats }`.
  - `object Hub` (états Compose) : `loggedIn`, `starting`, `ov`, `ai`, `online`, `sched`, `ver`, `tab`, `taskTick`,
    `showSettings`, `textSheet`, piles `paths: Map<Tab, SnapshotStateList<Route>>`, `execTarget`, `execCommand`,
    `mB`, `mU`, `mD`, `mJobs`, `apps`, `appsFull`, `appsScan`, `appsErr`, `storeJobs`, `storeOpts`, `chat: ChatModel`,
    `guests`, `hermes`, `exec`, `guest(id)`, `guestByVmid(vmid)` ; fonctions `start()`, `afterLogin()`, `refresh()`,
    `logout()`, `toast(text, seconds): Long`, `dismissToast(id)`, `fail(e)`, `ACT`, `AUTO_OK`, `describe(a)`,
    `runAction(a, skipConfirm)`, `track(res, label)`, `loadSched()`, `saveSched(body)`, `tName(t)`, `loadMaint(refresh)`,
    `diskState(d)`, `bkState(g)`, `ctsToUpdate`, `maintSummary`, `maintAlert`, `loadApps(rescan)`, `saveApp(body)`,
    `addJob(j)`, `saveJobs()`, `checkVersion(force)`, `doUpdate()`, `open(r)`, `openLink(h)`, `runInExec(target,
    command)`, `scope: CoroutineScope`.
  - `App.kt` : `MainActivity` (thème clair/sombre/auto + accent depuis les préférences, lien de notification en
    extra `url` → `Hub.openLink`), `Root()`, `LoginView()`, `MainTabs()`, `HubTopBar(title, live)` (point en direct +
    roue avec pastille), `BackHandler` qui dépile la pile de l'onglet courant ; boucle 5 s et 5 min tant que l'activité
    est au premier plan (`repeatOnLifecycle(STARTED)`), `chat.stopFollowing()` / `chat.resumeRuns()` sur
    arrière-plan / retour.
- [x] **Step 1:** porter `Hub.swift` (sauf APNs : remplacé par `Push` en Task 9) et `App.swift`.
- [x] **Step 2:** onglets provisoires (texte) pour les écrans pas encore portés ; `assembleDebug` → compile.

### Task 5: Serveur et Machines (`ServerView.kt`, `GuestsView.kt`, `SchedView.kt`)

**Files:** Create `ServerView.kt`, `GuestsView.kt`, `SchedView.kt` (même dossier).

**Interfaces:**
- Consumes : `Hub`, `API`, `Dialog`, composants.
- Produces : `ServerView()`, `UsageChart(series, …)` + `TimeframePicker`, `GuestsView()`, `GuestDetail(id)`,
  `ResourcesSheet`, `SchedView()`, `SchedEditor`, `GuestSchedSheet`.
- [x] **Step 1:** porter les trois fichiers Swift : mêmes sections, mêmes appels (`/api/rrd`, `/api/guest`,
  `/api/snapshots`, `/api/backups`, `/api/guest/config`, `/api/schedules`, actions via `Hub.runAction`) ; graphiques
  sur `Canvas` (courbe + aire, 1 h / 24 h / 7 j / 30 j) ; sélecteur d'heure `TimePicker` material3.
- [x] **Step 2:** `assembleDebug` → compile.

### Task 6: Apps, Store, Commandes (`AppsView.kt`, `ExecView.kt`)

**Files:** Create `AppsView.kt`, `ExecView.kt`.

**Interfaces:**
- Produces : `AppsView()`, `AppLogo(app)`, `StoreView()`, `StoreItemSheet`, `JobSheet`, `ExecView()`, `CronEditor`.
- [x] **Step 1:** porter `AppsView.swift` (logos chargés par `HttpURLConnection` + `BitmapFactory`, cache mémoire)
  et `ExecView.swift` (historique gardé dans les préférences, crontab, éditeur de planification).
- [x] **Step 2:** `assembleDebug` → compile.

### Task 7: Maintenance et Journal (`MaintView.kt`)

**Files:** Create `MaintView.kt`.

**Interfaces:**
- Produces : `MaintView()`, `TextSheetView(sheet)`, `data class TextSheet(val title: String, val text: String)`,
  `BackupJobEditor`, `JournalView(filter)`.
- [x] **Step 1:** porter `MaintView.swift` (sauvegardes, disques SMART, mises à jour avec snapshot, tâches de
  sauvegarde, journal par jour avec liens `openLink`).
- [x] **Step 2:** `assembleDebug` → compile.

### Task 8: Assistant (`ChatView.kt`, `AssistantView.kt`)

**Files:** Create `ChatView.kt`, `AssistantView.kt`.

**Interfaces:**
- Produces : `data class Approval`, `class Msg`, `class Conv`, `class ChatModel` (états Compose : `conv`, `chats`,
  `busy`, `prompt`… ; `initChats`, `openConv`, `newConv`, `deleteConv`, `ask`, `send`, `follow(runId)`,
  `stopFollowing`, `resumeRuns`, `answerApproval(msg, index, choice)`, `runBlock`, `approveLxc`, `openReport`,
  `openLatestReport`, `reportNow`), `ChatView()`, `MessageView`, `ChatsView()`, `PermsSheet`, `data class AiChoice`,
  `Hub.aiProviders`, `Hub.aiChoice(j)`, `Hub.aiLabel(c)`, `Hub.loadAi()`, `Hub.testAi(id)`, `AiPicker`,
  `ProviderSheet`, `AssistantSection()`.
- [x] **Step 1:** porter `ChatView.swift` : SSE par `API.stream`, réponses en cours reprises, cartes d'accord
  `once`/`session`/`deny` (« Une fois », « Pour cette conversation », « Refuser ») pour les `run_id` en `pvh_`, blocs
  ```` ```pvehub ```` et accords LXC, badge `by`, sélecteur fournisseur/modèle par conversation (`ai`), markdown en
  ligne (gras, italique, code) en `AnnotatedString`.
- [x] **Step 2:** porter `AssistantView.swift`.
- [x] **Step 3:** `assembleDebug` → compile.

### Task 9: Réglages et alertes (`SettingsView.kt`, `Push.kt`)

**Files:** Create `SettingsView.kt`, `Push.kt` ; Modify `AndroidManifest.xml` (service `PushService`).

**Interfaces:**
- Produces : `SettingsView()`, `object Push { fun enable(activity); suspend fun subscribe(endpoint: PushEndpoint);
  suspend fun disable(); val distributorInstalled(ctx): Boolean }`, `class PushServiceImpl : PushService`.
- [x] **Step 1:** `Push.kt` : `UnifiedPush.register(ctx, vapid = key de GET /api/push)` après
  `tryUseCurrentOrDefaultDistributor` ; `onNewEndpoint` → `POST /api/push/subscribe {subscription:{endpoint,
  keys:{p256dh: pubKeySet.pubKey, auth: pubKeySet.auth}}, name: Build.MODEL}` (endpoint gardé dans les préférences) ;
  `onMessage` → JSON `{title, body, url, tag}` → notification canal « Alertes », `tag` comme étiquette, `PendingIntent`
  vers `MainActivity` avec `url` ; `onUnregistered` → oublie l'endpoint. Déconnexion : `/api/push/unsubscribe` +
  `UnifiedPush.unregister`.
- [x] **Step 2:** porter `SettingsView.swift` (Notifications : état, « Installer ntfy », Tester ; alertes ;
  Assistant ; Apparence ; Sécurité : appareils, mot de passe ; Mise à jour ; Déconnexion).
- [x] **Step 3:** `assembleDebug` → compile ; `./gradlew test` → passe.

### Task 10: Vérification sur émulateur

**Files:** outils jetables dans le dossier scratchpad (hors dépôt) : `demo_server.py`.

- [x] **Step 1:** `sdkmanager "emulator" "system-images;android-36;google_apis;x86_64"` ; `avdmanager create avd`.
- [x] **Step 2:** `demo_server.py` : charge `app/server.py` comme `test_server.py`, remplace `srv.pve` par des données
  de démonstration (2 nœuds, VM et CT, snapshots, sauvegardes, rrd), `DATA_DIR` jetable, mot de passe de test, et un
  faux point d'accès au format OpenAI qui répond en flux puis demande `run_command`.
- [x] **Step 3:** émulateur sans fenêtre, `adb install`, connexion à `http://10.0.2.2:8080`, parcours de chaque écran
  avec `adb shell input` + captures `adb exec-out screencap -p`, bouton retour, rotation, arrière-plan pendant une
  réponse de l'assistant, carte d'accord.
- [x] **Step 4:** corriger ce qui casse, recompiler, revérifier.

### Task 11: Signature, workflow GitHub, README

**Files:**
- Create: `.github/workflows/android.yml`, `android/README.md`
- Modify: `README.md` (lien vers l'app Android)

- [x] **Step 1:** `keytool -genkeypair -keystore android/pvehub-release.jks -alias pvehub -keyalg RSA -keysize 4096
  -validity 36500` + `android/keystore.properties` (hors git) ; `assembleRelease` → APK signé, `apksigner verify`.
- [x] **Step 2:** `android.yml` (`workflow_dispatch`, `ubuntu-latest`, `actions/setup-java` 21, secrets décodés dans
  `keystore.properties`, `./gradlew assembleRelease -PversionCode=${{ github.run_number }}`, `gh release create
  android-N PVEHub-N.apk`), avec `permissions: contents: write`.
- [x] **Step 3:** `android/README.md` : prérequis, compiler, installer (`adb install`, ou copier l'APK), alertes
  avec ntfy, secrets GitHub, publier une version, limites ; ligne dans le README principal.
