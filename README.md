# BgTube 🎧

Je voulais juste une app pour écouter YouTube et YouTube Music **en arrière-plan, tranquille** :
écran éteint, en changeant d'app, sans payer Premium et sans pubs.
Du coup je l'ai faite. Enfin, je l'ai fait faire : merci les LLM, codé en 5 min (et quelques allers-retours
pour que YouTube arrête de bloquer la lecture 🙃).

> ⚠️ **Testé uniquement sur mon téléphone** (un Samsung sous Android récent). Aucune garantie que ça marche
> ailleurs, ni que ça marche encore demain : YouTube change régulièrement ses protections.
> Projet perso, pas affilié à YouTube/Google. La lecture en arrière-plan sans Premium va contre leurs
> conditions d'utilisation : à utiliser pour toi, en connaissance de cause.

## Ce que ça fait

- 🔎 **Recherche** YouTube Music (morceaux) ou YouTube (vidéos), avec suggestions pendant que tu tapes
- 🔗 Coller un lien YouTube / YouTube Music, ou **Partager** une vidéo depuis l'app YouTube → BgTube
- 🔊 **Audio seul**, en arrière-plan : écran éteint, autre app ouverte, app fermée des récents
- 🔔 Lecteur dans la **barre de notifications**, sur l'**écran verrouillé**, contrôles casque / Bluetooth
- ❤️ **Titres likés** et **playlists** (lecture normale ou aléatoire)
- 🕘 **Historique** d'écoute
- ✨ **Recos perso** (« Pour toi ») calculées à partir de ce que tu écoutes et likes
- 📻 **Lecture auto** : quand la file est finie, ça enchaîne sur des sons similaires (désactivable)

Tout est stocké **en local sur le téléphone** : pas de compte, pas de serveur, rien n'est envoyé ailleurs
qu'à YouTube pour lire la musique.

### Comment marchent les recos

Pas d'IA ni de compte Google, juste un petit algo maison :
1. il prend tes titres les plus écoutés (en favorisant les écoutes récentes), tes derniers sons et quelques likes ;
2. il récupère les titres que YouTube considère comme similaires pour chacun ;
3. un titre marque des points chaque fois qu'il revient (plus il est haut dans la liste, plus il en marque),
   avec un bonus pour les artistes que tu écoutes souvent ;
4. il retire ce que tu as écouté ces 3 derniers jours pour garder de la découverte.

Bouton ↻ sur l'accueil pour recalculer.

## Installer

1. Onglet **Releases** du repo → `BgTube.apk` → le télécharger **depuis Samsung Internet ou Chrome**
   (Brave bloque les APK)
2. Ouvrir le fichier, autoriser « Installer des applis inconnues » pour le navigateur
3. Accepter les **notifications** au premier lancement (pour avoir le lecteur dans la barre du haut)

Si Play Protect râle : « Plus de détails » → « Installer quand même ».

## Mises à jour

GitHub Actions recompile l'app à chaque push **et chaque lundi** avec la dernière version de
[NewPipeExtractor](https://github.com/TeamNewPipe/NewPipeExtractor) (la lib qui parle à YouTube).
Si un jour plus rien ne se lance : onglet Actions → *Build APK* → *Run workflow*, puis réinstaller l'APK
par-dessus (tes playlists et ton historique sont gardés).

## Technique

- Kotlin + Jetpack Compose
- Media3 / ExoPlayer dans un `MediaSessionService` pour la lecture en arrière-plan + notification
- NewPipeExtractor pour la recherche, les suggestions, les titres similaires et les flux audio
- Les liens audio sont récupérés au moment de jouer chaque titre (résolution « paresseuse »),
  via le même client HTTP que l'extraction (les liens YouTube sont liés à l'IP qui les demande)
- Requêtes vers les serveurs vidéo faites comme NewPipe (POST, User-Agent du client visionOS)

`debug.keystore` est une clé de signature de debug standard (mot de passe `android`) committée exprès
pour que chaque nouvelle version s'installe par-dessus l'ancienne. Rien de secret.
