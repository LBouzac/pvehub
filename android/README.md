# PVE Hub pour Android

Petite app qui affiche l'interface web de ton serveur PVE Hub en plein écran (rien à changer côté serveur). Au premier
lancement : adresse du serveur (`http://IP:8080` ou ton adresse Tailscale en `https://`), puis connexion comme sur le
web. Les liens vers tes apps et les sites externes s'ouvrent dans le navigateur du téléphone. Si le serveur ne répond
pas, l'app propose de réessayer ou de changer d'adresse.

## Récupérer l'APK

GitHub → *Actions* → *Android APK* : chaque modification de `android/` lance une build (ou *Run workflow* à la main).
Dans la build terminée, télécharge l'artefact `PVEHub-apk` (un zip contenant `PVEHub.apk`), ouvre l'APK sur le
téléphone et autorise l'installation d'applications inconnues quand Android le demande.

## Signature fixe (pour les mises à jour)

Sans secrets, l'APK est signé avec une clé de debug générée par le runner : elle change à chaque build, donc il faut
désinstaller l'app avant d'installer une nouvelle version. Pour installer les nouvelles versions par-dessus, crée une
clé une fois pour toutes (garde le fichier, sans lui plus de mise à jour possible) :

```bash
keytool -genkeypair -keystore pvehub.jks -alias pvehub -keyalg RSA -keysize 4096 -validity 36500 -dname CN=PVEHub
base64 -w0 pvehub.jks   # → secret ANDROID_KEYSTORE
```

Puis dans *Settings* → *Secrets and variables* → *Actions* : `ANDROID_KEYSTORE` (la sortie de `base64`) et
`ANDROID_KEYSTORE_PASSWORD` (le mot de passe choisi dans `keytool`).

## Compiler sur le PC

Avec le SDK Android (`ANDROID_HOME`) et Gradle 8.14 : `cd android && gradle assembleRelease`.

## Limites

Pas de notifications sur Android pour l'instant : la vue web d'une app ne reçoit pas les notifications push du web.
Pour les avoir, installe plutôt la page depuis Chrome (*Ajouter à l'écran d'accueil*) en `https://`.
