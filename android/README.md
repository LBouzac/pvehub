# PVE Hub pour Android

App native Kotlin et Jetpack Compose, pour Android 8 ou plus récent. Elle utilise l'API de ton serveur PVE Hub telle
quelle : rien à changer côté serveur. Mêmes écrans que l'app iPhone : Serveur, Machines, Horaires, Apps et Store,
Commandes et crontab, Maintenance, Journal, Assistant et Réglages.

## Installer

1. Sur le téléphone, ouvre la [page des versions](https://github.com/LBouzac/pvehub/releases), prends la plus récente
   nommée « PVE Hub pour Android » et télécharge `PVEHub-N.apk`.
2. Ouvre le fichier. Android demande d'autoriser ton navigateur à installer des apps : accepte.
3. Au premier lancement : adresse du serveur (`http://IP:8080`, ou ton adresse Tailscale en `https://`) et mot de passe.

L'app ne se met pas à jour toute seule : pour une nouvelle version, installe le nouvel APK par-dessus. Tu restes
connecté.

## Alertes

Elles passent par [ntfy](https://ntfy.sh), une app gratuite qui reçoit les messages à la place de PVE Hub. Ils sont
chiffrés de bout en bout : ntfy ne peut pas les lire.

1. Installe ntfy (Play Store ou F-Droid) et ouvre-la une fois.
2. Dans PVE Hub : *Réglages* → *Notifications* → **Activer les notifications sur ce téléphone**.
3. Touche **Envoyer une notification de test**.

Si les alertes arrivent en retard, retire ntfy de l'optimisation de la batterie dans les réglages d'Android. Avec ton
propre serveur ntfy, son adresse doit être en `https://`. Une autre app compatible UnifiedPush convient aussi.

## Compiler

Il faut un JDK 21 et le SDK Android (`ANDROID_HOME`, ou `sdk.dir` dans `local.properties`).

```bash
cd android
./gradlew test            # vérifie la logique, sans téléphone
./gradlew assembleDebug   # app/build/outputs/apk/debug/app-debug.apk
```

`adb install -r` installe l'APK sur un téléphone branché en USB (débogage USB activé). Une version debug et une version
publiée n'ont pas la même signature : désinstalle l'une avant d'installer l'autre.

## Clé de signature

Android n'accepte une mise à jour que si elle est signée avec la même clé que la version installée. Deux fichiers, hors
de git, à garder ensemble :

- `pvehub-release.jks` : la clé
- `keystore.properties` : son mot de passe

**Garde une copie des deux ailleurs que sur ce PC**, dans un gestionnaire de mots de passe par exemple. Si la clé est
perdue, il faut désinstaller l'app partout avant d'installer les versions suivantes. Si elle est volée, quelqu'un peut
publier une fausse mise à jour.

Avec ces fichiers, `./gradlew assembleRelease` produit `app/build/outputs/apk/release/app-release.apk`, signé.

Pour repartir d'une clé neuve (autre dépôt) :

```bash
keytool -genkeypair -keystore pvehub-release.jks -alias pvehub -keyalg RSA -keysize 4096 -validity 36500 -dname "CN=PVE Hub"
```

puis, dans `keystore.properties` :

```
storeFile=pvehub-release.jks
storePassword=MOT_DE_PASSE
keyAlias=pvehub
keyPassword=MOT_DE_PASSE
```

## Publier une version

Le workflow `.github/workflows/android.yml` compile, signe et publie l'APK. Une fois pour toutes, donne-lui la clé
(depuis la racine du dépôt, avec `gh` connecté) :

```bash
base64 -w0 android/pvehub-release.jks | gh secret set ANDROID_KEYSTORE
```

```bash
sed -n 's/^storePassword=//p' android/keystore.properties | tr -d '\n' | gh secret set ANDROID_KEYSTORE_PASSWORD
```

Ensuite, *Actions* → *Android APK* → *Run workflow*. L'APK apparaît dans les versions du dépôt, numéroté
automatiquement. Publie toujours par ce workflow : un APK compilé à la main porte le numéro 1, et Android refuse de
l'installer par-dessus une version plus récente.

## Limites

- Sans ntfy ou équivalent, pas d'alertes dans l'app.
- `http://` est accepté pour le réseau local ; hors de chez toi, utilise l'adresse Tailscale en `https://`.
- Pas de mise en page propre aux tablettes, ni de « Quoi de neuf » et de fonds teinté et contrasté, propres à la
  version web.
