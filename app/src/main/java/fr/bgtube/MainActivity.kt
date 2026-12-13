package fr.bgtube

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import kotlinx.coroutines.launch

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
        if (p.isPlaying) ui.error = null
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
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }

        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        controllerFuture = MediaController.Builder(this, token).buildAsync()
        controllerFuture.addListener({
            val c = controllerFuture.get()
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
                ui.results = Yt.search(q, ui.music)
                if (ui.results.isEmpty()) toast("Aucun résultat")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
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
                toast("Recos indisponibles : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.recosLoading = false
            }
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
