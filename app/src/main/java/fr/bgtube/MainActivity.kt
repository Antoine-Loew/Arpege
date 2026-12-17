package fr.bgtube

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : ComponentActivity() {

    private val ui = UiState()
    private lateinit var controllerFuture: ListenableFuture<MediaController>

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = sync(player)

        override fun onPlayerError(error: PlaybackException) {
            ui.error = ErrorLog.last ?: error.errorCodeName
        }
    }

    private fun sync(p: Player) {
        ui.current = if (p.mediaItemCount > 0) p.currentMediaItem?.toTrack() else null
        ui.playing = p.isPlaying
        ui.buffering = p.playbackState == Player.STATE_BUFFERING
        ui.repeat = p.repeatMode
        if (p.isPlaying || (p.playbackState == Player.STATE_BUFFERING && p.playerError == null)) ui.error = null
    }

    private val pickImport = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importFile(uri)
    }

    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) writeBackup(uri)
    }
    private val pickBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readBackup(uri)
    }

    private val actions by lazy {
        Actions(
            play = { list, index -> playList(list, index) },
            shuffle = { list -> if (list.isNotEmpty()) playList(list.shuffled(), 0) },
            playNext = { t ->
                withController { c ->
                    if (c.mediaItemCount == 0) playList(listOf(t), 0)
                    else {
                        c.addMediaItem(c.currentMediaItemIndex + 1, Yt.mediaItem(t))
                        toast("Lu juste après")
                    }
                }
            },
            enqueue = { t ->
                withController { c ->
                    if (c.mediaItemCount == 0) playList(listOf(t), 0)
                    else {
                        c.addMediaItem(Yt.mediaItem(t))
                        toast("Ajouté à la file d'attente")
                    }
                }
            },
            search = ::search,
            queryChange = ::onQueryChange,
            refreshRecos = { loadRecos(force = true) },
            ensureRecos = { loadRecos(force = false) },
            openNotifSettings = ::openNotifSettings,
            openReport = {
                ui.report = Diag.report(this)
                Diag.markSeen(this)
                ui.problem = null
            },
            dismissProblem = {
                Diag.markSeen(this)
                ui.problem = null
            },
            copyReport = {
                val cm = getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Rapport Arpège", ui.report ?: ""))
                toast("Rapport copié")
            },
            shareReport = {
                runCatching {
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, ui.report ?: ""),
                            "Partager le rapport",
                        )
                    )
                }
            },
            checkUpdate = { checkUpdate(manual = true) },
            startUpdate = ::startUpdate,
            dismissUpdate = {
                ui.update?.let { Updater.dismiss(this, it.version) }
                ui.update = null
            },
            pickImportFile = {
                ui.showImport = false
                pickImport.launch(arrayOf("application/zip", "application/x-zip-compressed", "text/*", "application/octet-stream"))
            },
            discover = ::discover,
            next = ::skipNext,
            loadMore = ::loadMore,
            cacheSize = { AudioCache.sizeBytes(this) },
            setCacheMb = { mb ->
                Library.updateCacheMb(mb)
                lifecycleScope.launch(Dispatchers.IO) { AudioCache.setMaxMb(this@MainActivity, mb) }
            },
            clearCache = {
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { AudioCache.clear(this@MainActivity) }
                    toast("Cache vidé")
                }
            },
            previous = ::skipPrevious,
            backup = {
                val day = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).format(java.util.Date())
                exportBackup.launch("arpege-sauvegarde-$day.json")
            },
            restore = { pickBackup.launch(arrayOf("application/json", "text/*", "application/octet-stream")) },
            importLink = { link ->
                ui.showImport = false
                importPlaylistLink(link)
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        Diag.log("ui", "écran ouvert")

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture.addListener({
            // L'écran a pu être fermé / recréé avant la connexion au lecteur (rotation, retour rapide…) :
            // la connexion est alors annulée, ce n'est pas une erreur. (Plantage trouvé par le banc de stimuli.)
            if (controllerFuture.isCancelled || isDestroyed) return@addListener
            val c = try {
                controllerFuture.get()
            } catch (e: Exception) {
                Diag.log("ui", "connexion au lecteur impossible : ${e.javaClass.simpleName}")
                return@addListener
            }
            c.addListener(listener)
            ui.player = c
            sync(c)
        }, ContextCompat.getMainExecutor(this))

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Color(0xFFFF5C77))) {
                AppRoot(ui, actions)
            }
        }

        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        ui.problem = Diag.unseenProblem(this)
        if (Updater.shouldAutoCheck(this)) checkUpdate(manual = false)
        ui.notifOff = !NotificationManagerCompat.from(this).areNotificationsEnabled()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onDestroy() {
        ui.player?.removeListener(listener)
        MediaController.releaseFuture(controllerFuture)
        super.onDestroy()
    }

    // ---- Lecture ----

    private fun withController(block: (MediaController) -> Unit) {
        lifecycleScope.launch {
            val c = try {
                controllerFuture.await()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Lecteur indisponible")
                return@launch
            }
            block(c)
        }
    }

    private fun playList(tracks: List<Track>, index: Int) {
        if (tracks.isEmpty()) return
        withController { c ->
            c.setMediaItems(tracks.map { Yt.mediaItem(it) }, index.coerceIn(0, tracks.size - 1), 0L)
            c.prepare()
            c.play()
        }
    }

    private fun playLink(link: String) {
        lifecycleScope.launch {
            ui.loading = true
            try {
                playList(listOf(Yt.track(link)), 0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("erreur", "lien : ${e.javaClass.simpleName}: ${e.message}")
                toast("Lecture impossible : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.loading = false
            }
        }
    }

    /** Lien partagé depuis YouTube / YouTube Music -> lecture directe. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val link = Yt.findLink(text)
        if (link == null) toast("Pas de lien YouTube dans ce partage") else playLink(link)
    }

    // ---- Recherche ----

    private var suggestJob: Job? = null
    private var searchSession: Yt.SearchSession? = null

    /** Arrivé en bas des résultats : on charge la page suivante. */
    private fun loadMore() {
        val session = searchSession ?: return
        if (ui.loadingMore || !session.hasMore) return
        ui.loadingMore = true
        lifecycleScope.launch {
            try {
                val more = Yt.searchMore(session)
                if (searchSession === session) {
                    val known = ui.results.map { it.url }.toHashSet()
                    ui.results = ui.results + more.filter { known.add(it.url) }
                    ui.hasMore = session.hasMore
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("erreur", "page suivante : ${e.javaClass.simpleName}: ${e.message}")
                ui.hasMore = false
            } finally {
                ui.loadingMore = false
            }
        }
    }

    private fun onQueryChange(q: String) {
        ui.query = q
        if (q.isNotEmpty()) ui.screen = Screen.SEARCH
        suggestJob?.cancel()
        if (q.isBlank() || Yt.findLink(q) != null) {
            ui.suggestions = emptyList()
            return
        }
        suggestJob = lifecycleScope.launch {
            delay(250)
            ui.suggestions = try {
                Yt.suggest(q).take(8)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList()
            }
        }
    }

    private fun search() {
        suggestJob?.cancel()
        ui.suggestions = emptyList()
        val q = ui.query.trim()
        if (q.isEmpty()) return
        Yt.findLink(q)?.let { playLink(it); return }
        ui.screen = Screen.SEARCH
        lifecycleScope.launch {
            ui.loading = true
            try {
                val (tracks, session) = Yt.search(q, ui.music)
                searchSession = session
                ui.results = tracks
                ui.hasMore = session.hasMore
                if (ui.results.isEmpty()) toast("Aucun résultat")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("erreur", "recherche : ${e.javaClass.simpleName}: ${e.message}")
                toast("Recherche impossible : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.loading = false
            }
        }
    }

    // ---- Recos ----

    private fun loadRecos(force: Boolean) {
        if (ui.recosLoading || (!force && ui.recosLoaded)) return
        ui.recosLoading = true
        lifecycleScope.launch {
            try {
                val mixes = Reco.mixes()
                ui.mixes = mixes
                ui.recos = Reco.blend(mixes)
                ui.openMix = ui.openMix?.let { old -> mixes.firstOrNull { it.id == old.id } }
                ui.recosLoaded = true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("erreur", "recos : ${e.javaClass.simpleName}: ${e.message}")
                toast("Recos indisponibles : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.recosLoading = false
            }
        }
    }

    // ---- Boutons précédent / suivant ----

    private fun queueIds(c: MediaController) = (0 until c.mediaItemCount).map { c.getMediaItemAt(it).mediaId }.toSet()

    /**
     * Suivant : titre suivant de la file. Si on est au bout (la lecture auto n'a pas encore eu le
     * temps d'ajouter un son, ou elle est désactivée), on va chercher tout de suite un son similaire.
     */
    private fun skipNext() = withController { c ->
        if (c.hasNextMediaItem()) {
            c.seekToNextMediaItem()
            c.play()
            return@withController
        }
        val current = c.currentMediaItem?.mediaId ?: return@withController
        lifecycleScope.launch {
            ui.loading = true
            try {
                val related = Yt.related(current)
                val queue = queueIds(c)
                val dayAgo = System.currentTimeMillis() - 86_400_000L
                val recent = Library.stats.values.filter { it.lastPlayed > dayAgo }.map { it.track.url }.toSet()
                val next = Reco.pickNext(related, queue + recent) ?: Reco.pickNext(related, queue)
                if (next == null) {
                    toast("Rien à enchaîner après ce titre")
                } else {
                    if (!c.hasNextMediaItem()) c.addMediaItem(Yt.mediaItem(next)) // la lecture auto a pu passer avant
                    c.seekToNextMediaItem()
                    c.play()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Impossible de passer au suivant : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.loading = false
            }
        }
    }

    /**
     * Précédent : 1er appui = retour au début du titre ; 2e appui (dans les 3 premières secondes)
     * = titre d'avant. S'il n'y a rien avant dans la file (ex. lancé depuis la recherche),
     * on reprend le dernier son écouté dans l'historique.
     */
    private fun skipPrevious() = withController { c ->
        if (c.currentPosition > 3_000) {
            c.seekTo(0)
            return@withController
        }
        if (c.hasPreviousMediaItem()) {
            c.seekToPreviousMediaItem()
            c.play()
            return@withController
        }
        val queue = queueIds(c)
        val previous = Library.recent().map { it.track }.firstOrNull { it.url !in queue }
        if (previous == null) {
            c.seekTo(0)
            return@withController
        }
        c.addMediaItem(0, Yt.mediaItem(previous))
        c.seekToPreviousMediaItem()
        c.play()
    }

    // ---- Mises à jour depuis GitHub ----

    private fun checkUpdate(manual: Boolean) {
        lifecycleScope.launch {
            try {
                val rel = Updater.newerRelease(this@MainActivity)
                when {
                    rel == null -> if (manual) toast("Tu as déjà la dernière version (v0.${Updater.currentVersion(this@MainActivity)})")
                    manual || !Updater.wasDismissed(this@MainActivity, rel.version) -> ui.update = rel
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("maj", "vérification impossible : ${e.message}")
                if (manual) toast("Vérification impossible : ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun startUpdate() {
        val rel = ui.update ?: return
        if (ui.updateProgress != null) return
        lifecycleScope.launch {
            ui.updateProgress = 0f
            try {
                Diag.log("maj", "téléchargement de ${rel.name}")
                val apk = Updater.download(this@MainActivity, rel) { p -> runOnUiThread { ui.updateProgress = p } }
                if (!Updater.install(this@MainActivity, apk)) {
                    toast("Autorise Arpège à installer des applis, puis appuie à nouveau sur « Mettre à jour »")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Diag.log("maj", "échec : ${e.message}")
                toast("Mise à jour impossible : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.updateProgress = null
            }
        }
    }

    // ---- Sauvegarde ----

    private fun writeBackup(uri: Uri) {
        lifecycleScope.launch {
            try {
                val text = Library.exportJson()
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray()) }
                        ?: throw IllegalStateException("fichier inaccessible")
                }
                toast("Sauvegarde enregistrée")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Sauvegarde impossible : ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    private fun readBackup(uri: Uri) {
        lifecycleScope.launch {
            try {
                val text = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { input ->
                        Importer.readLimited(input, 50 * 1024 * 1024).toString(Charsets.UTF_8)
                    } ?: throw IllegalStateException("fichier illisible")
                }
                val summary = Library.restoreJson(text)
                ui.recosLoaded = false
                toast(summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Ce fichier n'est pas une sauvegarde Arpège valide")
            }
        }
    }

    // ---- Découverte ----

    private fun discover() {
        if (ui.loading) return
        lifecycleScope.launch {
            ui.loading = true
            try {
                val list = Reco.discovery()
                if (list.isEmpty()) {
                    toast("Écoute ou like quelques sons d'abord, la découverte part de tes goûts")
                } else {
                    ui.openMix = Mix("discovery", "Découverte", "Des artistes que tu n'as jamais écoutés", list)
                    ui.screen = Screen.HOME
                    playList(list, 0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Découverte impossible : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.loading = false
            }
        }
    }

    // ---- Import (Takeout / lien de playlist) ----

    /** Lance [work] en affichant la progression lue dans [counter] (sur [total] si connu). */
    private fun runImport(label: String, total: () -> Int, counter: AtomicInteger, work: suspend () -> String) {
        if (ui.importStatus != null) {
            toast("Un import est déjà en cours")
            return
        }
        ui.importStatus = label
        ui.importFraction = null
        lifecycleScope.launch {
            val ticker = launch {
                while (isActive) {
                    val t = total()
                    val n = counter.get()
                    if (t > 0) {
                        ui.importStatus = "$label $n / $t"
                        ui.importFraction = (n.toFloat() / t).coerceIn(0f, 1f)
                    } else if (n > 0) {
                        ui.importStatus = "$label $n"
                    }
                    delay(300)
                }
            }
            try {
                val summary = work()
                ui.recosLoaded = false
                loadRecos(force = true)
                toast(summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Import impossible : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ticker.cancel()
                ui.importStatus = null
                ui.importFraction = null
            }
        }
    }

    private fun importFile(uri: Uri) {
        val counter = AtomicInteger(0)
        var total = 0
        runImport("Import des titres…", { total }, counter) {
            val parsed = withContext(Dispatchers.IO) { Importer.read(this@MainActivity, uri) }
            if (parsed.isEmpty()) throw IllegalStateException("aucun titre trouvé dans ce fichier")
            total = parsed.sumOf { it.ids.size }
            var likes = 0
            var lists = 0
            for (p in parsed) {
                val tracks = Importer.resolve(p.ids, counter)
                if (p.isLikes || !p.fromZip) likes += Library.importLikes(tracks)
                else if (tracks.isNotEmpty()) {
                    Library.importPlaylist(p.name, tracks)
                    lists++
                }
            }
            buildString {
                append("$likes like")
                if (likes > 1) append("s")
                append(" importé")
                if (likes > 1) append("s")
                if (lists > 0) append(" + $lists playlist").append(if (lists > 1) "s" else "")
            }
        }
    }

    private fun importPlaylistLink(link: String) {
        val counter = AtomicInteger(0)
        runImport("Lecture de la playlist…", { 0 }, counter) {
            val (name, tracks) = Importer.fromPlaylistLink(link.trim(), counter)
            if (tracks.isEmpty()) throw IllegalStateException("playlist vide ou privée")
            Library.importPlaylist(name, tracks)
            "« $name » importée (${tracks.size} titres)"
        }
    }

    private fun openNotifSettings() {
        runCatching {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            )
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
