# BgTube

App Android perso pour écouter YouTube et YouTube Music **en arrière-plan** (écran éteint, autre app ouverte).

## Fonctionnalités
- Recherche YouTube Music (morceaux) ou YouTube (vidéos)
- Coller un lien YouTube / YouTube Music dans la barre de recherche
- **Partager** une vidéo depuis l'app YouTube → BgTube → ça joue direct
- Audio seul (économise data et batterie)
- Notification + contrôles écran verrouillé / casque Bluetooth
- File d'attente (bouton `+`)

## Installer
1. Onglet **Releases** du repo → `BgTube.apk` → télécharger sur le téléphone
2. Ouvrir le fichier, autoriser "Installer des applis inconnues" pour ton navigateur
3. Accepter la notification au premier lancement (nécessaire pour la lecture en arrière-plan)

Si Play Protect râle : « Plus de détails » → « Installer quand même ».

## Mises à jour
Le workflow GitHub Actions recompile l'app à chaque push et chaque lundi avec la dernière version de
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor). Si YouTube casse la lecture,
relance le workflow (Actions → Build APK → Run workflow) puis réinstalle l'APK : ça s'installe par-dessus.

## Technique
Kotlin + Jetpack Compose, Media3/ExoPlayer (`MediaSessionService`) pour la lecture en arrière-plan,
NewPipeExtractor pour la recherche et les flux audio.

`debug.keystore` est une clé de signature de debug standard (mot de passe `android`) committée exprès
pour que chaque nouvelle version s'installe par-dessus l'ancienne. Rien de secret.
