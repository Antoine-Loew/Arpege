# Arpège 🎵

Je voulais juste une app pour écouter YouTube et YouTube Music **en arrière-plan, tranquille** :
écran éteint, en changeant d'app.
Du coup je l'ai faite. Enfin, je l'ai fait faire : merci les LLM, codé en 5 min (et quelques allers-retours
pour que YouTube arrête de bloquer la lecture 🙃).

> ⚠️ **Testé uniquement sur mon téléphone** (un Samsung sous Android récent). Aucune garantie que ça marche
> ailleurs, ni que ça marche encore demain.
>
> Projet perso, fourni tel quel. **L'utilisation de l'app se fait sous ta seule responsabilité ;
> je décline toute responsabilité quant à son usage.**

## Ce que ça fait

- 🔎 **Recherche** YouTube Music (morceaux) ou YouTube (vidéos), avec suggestions pendant que tu tapes
- 🔗 Coller un lien YouTube / YouTube Music, ou **Partager** une vidéo depuis l'app YouTube → Arpège
- 🔊 **Audio seul**, en arrière-plan : écran éteint, autre app ouverte, app fermée des récents
- 🔔 Lecteur dans la **barre de notifications**, sur l'**écran verrouillé**, contrôles casque / Bluetooth
- ❤️ **Titres likés** et **playlists** (lecture normale ou aléatoire)
- 📥 **Import de tes likes YouTube Music** (et de tes playlists) via l'export Google Takeout,
  ou d'une playlist publique par son lien
- 🕘 **Historique** d'écoute
- ✨ **Recos perso** : un **mix par style** que tu écoutes (rap, chill, rock…) + un « Pour toi » qui mélange tout
- 🎲 **Découverte** : une sélection d'artistes que tu n'as jamais écoutés, mais proches de tes goûts
- 🔁 **Répétition** : de la file / playlist, ou 🔂 du titre en boucle
- 📻 **Lecture auto** : quand la file est finie, ça enchaîne sur des sons similaires (désactivable)

Tout est stocké **en local sur le téléphone** : pas de compte, pas de serveur, rien n'est envoyé ailleurs
qu'à YouTube pour lire la musique.

### Comment marchent les recos

Pas d'IA ni de compte, juste un petit algo maison :
1. il prend tes titres les plus écoutés (en favorisant les écoutes récentes), tes derniers sons et tes likes ;
2. il récupère les titres similaires de chacun ;
3. il **regroupe tes sons par style** : deux titres vont ensemble s'ils sont du même artiste, si l'un est dans
   les similaires de l'autre, ou si leurs similaires ont assez d'artistes en commun. Si t'écoutes du rap
   et du lo-fi, tu obtiens deux groupes séparés, sans que l'app ait besoin de connaître les genres ;
4. chaque groupe devient un **mix** (« Mix Rap », « Mix Chill / Lo-fi »…, le nom est deviné à partir des tags
   des vidéos, sinon c'est l'artiste principal) : un titre marque des points chaque fois qu'il revient dans
   les similaires du groupe, avec un bonus pour les artistes que tu écoutes souvent ;
5. il retire ce que tu as écouté ces 3 derniers jours pour garder de la découverte.

« Pour toi » pioche un peu dans chaque mix. Bouton ↻ sur l'accueil pour recalculer.

### Importer ses likes YouTube Music

Les likes sont privés, donc l'app passe par l'export officiel de Google (aucune connexion à ton compte
dans l'app) :
1. [takeout.google.com](https://takeout.google.com) → « Tout désélectionner »
2. Cocher « YouTube et YouTube Music » → « Toutes les données YouTube incluses » → ne garder que « playlists »
3. Créer l'export, télécharger le `.zip` reçu par mail
4. Dans l'app : Bibliothèque → Importer → choisir le `.zip` (ou juste le `.csv` des likes)

Les likes vont dans « Titres likés », les autres playlists sont recréées. Le fichier est lu sur le
téléphone, rien n'est envoyé ailleurs.

## Installer

Android 9 minimum.


1. Lien direct : https://github.com/Antoine-Loew/arpege/releases/download/latest/Arpege.apk
   (ou onglet **Releases** du repo → `Arpege.apk`) → le télécharger **depuis Samsung Internet ou Chrome**
   (Brave bloque les APK)
2. Ouvrir le fichier, autoriser « Installer des applis inconnues » pour le navigateur
3. Accepter les **notifications** au premier lancement (pour avoir le lecteur dans la barre du haut)

Si Play Protect râle : « Plus de détails » → « Installer quand même ».

## Mises à jour

L'app vérifie toute seule (au plus toutes les 6 h) s'il y a une nouvelle version sur GitHub et propose de
l'installer : téléchargement, vérification de l'empreinte SHA-256, puis installeur Android (qui vérifie la
signature). Bouton « Vérifier » dans Bibliothèque → Version. La première fois, Android demande d'autoriser
Arpège à installer des applis.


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

## Fiabilité : « terminaisons nerveuses » et banc de stimuli

**Dans l'app** (Bibliothèque → Diagnostic → Rapport) : un journal des événements (lecture, erreurs, réseau
perdu/retrouvé, service démarré/arrêté…), la trace des plantages, et les raisons d'arrêt officielles
d'Android (plantage, gel, mémoire, tuée par le système pendant la lecture…). Si l'app s'est arrêtée de façon
anormale, une carte le signale au lancement suivant. Tout reste sur le téléphone ; le rapport peut être
copié / partagé pour signaler un bug.

**Banc de stimuli** (`ci/stress.py`, workflow *Banc de stimuli*, ~20 min) : lancé à la main (onglet Actions),
chaque lundi, ou après une version dont le commit contient `[stimuli]`. L'APK publié est
installé sur un vrai Android 14 (émulateur) et soumis à une série de stimuli, en vérifiant après chacun
qu'il n'y a ni plantage, ni gel, ni processus mort, et que le lecteur est dans l'état attendu :
démarrage à froid, recherche, lecture, lien partagé, touches média (casque/Bluetooth), boutons du lecteur,
arrière-plan, écran éteint, mode Doze, coupures réseau longues et « réseau qui clignote », rotation,
changements d'onglets en rafale, lien vers une vidéo inexistante, pression mémoire, app tuée brutalement
pendant la lecture, et 3 000 touches au hasard (« singe »). Résultats, captures d'écran et logs : branche
`stress-report`. Les serveurs de test étant parfois bloqués par YouTube (anti-robot), ces cas sont signalés
à part (⚠️) et ne comptent pas comme des bugs.

## Sécurité

- **Signature** : l'APK publié est signé par GitHub Actions avec une clé privée stockée dans les
  *secrets* du repo (`ARPEGE_KEYSTORE`, `ARPEGE_KEYSTORE_PASSWORD`), jamais dans le code. Seules les
  versions signées avec cette clé peuvent mettre à jour l'app installée.
  Les toutes premières versions utilisaient une clé de debug publique ; le passage à la clé privée se fait
  par *rotation de clé* Android (`signing/lineage.bin`, qui ne contient aucune clé privée) : la mise à jour
  s'installe par-dessus sans perdre ses données, et l'ancienne clé ne peut plus rien publier ensuite.
- **Vérifier un APK** : l'empreinte SHA-256 de chaque version est indiquée dans la release.
- **Copies du projet (forks)** : elles se compilent avec une clé jetable, elles ne peuvent pas se faire
  passer pour l'app officielle.
- **Build** : version *release* (non débogable), actions GitHub épinglées sur des commits précis,
  JitPack limité aux bibliothèques GitHub.
- **App** : HTTPS uniquement, aucune donnée envoyée ailleurs qu'à YouTube, aucun compte, données perso
  stockées dans l'espace privé de l'app (sauvegarde / restauration manuelle depuis la Bibliothèque).
  Les autres apps du téléphone peuvent piloter la lecture (play/pause) mais pas y injecter de titres.
- **Point d'attention** : NewPipeExtractor est mis à jour automatiquement chaque semaine pour suivre les
  changements de YouTube. C'est pratique, mais ça veut dire faire confiance à leurs versions publiées.
