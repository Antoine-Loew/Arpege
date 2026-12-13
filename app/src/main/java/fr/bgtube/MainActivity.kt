package fr.bgtube

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import coil.compose.AsyncImage
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch

class UiState {
    var query by mutableStateOf("")
    var music by mutableStateOf(true)
    var results by mutableStateOf<List<Track>>(emptyList())
    var suggestions by mutableStateOf<List<String>>(emptyList())
    var loading by mutableStateOf(false)
    var player by mutableStateOf<Player?>(null)
    var title by mutableStateOf<String?>(null)
    var artist by mutableStateOf<String?>(null)
    var artwork by mutableStateOf<Uri?>(null)
    var playing by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
}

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
        val md = p.mediaMetadata
        ui.title = if (p.mediaItemCount > 0) md.title?.toString() ?: "…" else null
        ui.artist = md.artist?.toString()
        ui.artwork = md.artworkUri
        ui.playing = p.isPlaying
        if (p.isPlaying) ui.error = null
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
                AppScreen(ui, onQueryChange = ::onQueryChange, onSearch = ::search, onPlay = ::playNow, onQueue = ::enqueue)
            }
        }

        handleShare(intent)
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

    /** Lien partagé depuis YouTube / YouTube Music -> lecture directe. */
    private fun handleShare(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND) return
        val text = intent.getStringExtra(Intent.EXTRA_TEXT) ?: return
        val link = Yt.findLink(text)
        if (link == null) {
            toast("Pas de lien YouTube dans ce partage")
            return
        }
        play(link, addToQueue = false)
    }

    private var suggestJob: Job? = null

    private fun onQueryChange(q: String) {
        ui.query = q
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
        Yt.findLink(q)?.let { play(it, addToQueue = false); return }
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

    private fun playNow(t: Track) = play(t.url, addToQueue = false)
    private fun enqueue(t: Track) = play(t.url, addToQueue = true)

    private fun play(url: String, addToQueue: Boolean) {
        lifecycleScope.launch {
            ui.loading = true
            try {
                val item: MediaItem = Yt.resolve(url)
                val c = controllerFuture.await()
                if (addToQueue && c.mediaItemCount > 0) {
                    c.addMediaItem(item)
                    toast("Ajouté à la file d'attente")
                } else {
                    c.setMediaItem(item)
                    c.prepare()
                    c.play()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast("Lecture impossible : ${e.message ?: e.javaClass.simpleName}")
            } finally {
                ui.loading = false
            }
        }
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}

@Composable
fun AppScreen(
    ui: UiState,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    onPlay: (Track) -> Unit,
    onQueue: (Track) -> Unit,
) {
    val focus = LocalFocusManager.current
    val doSearch = { focus.clearFocus(); onSearch() }

    Scaffold(
        topBar = {
            Column(
                Modifier
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                OutlinedTextField(
                    value = ui.query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Rechercher ou coller un lien") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { doSearch() }),
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        if (ui.query.isNotEmpty()) {
                            IconButton(onClick = { onQueryChange("") }) { Icon(Icons.Filled.Clear, "Effacer") }
                        }
                    },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = ui.music,
                        onClick = { ui.music = true; if (ui.query.isNotBlank()) doSearch() },
                        label = { Text("YouTube Music") },
                    )
                    FilterChip(
                        selected = !ui.music,
                        onClick = { ui.music = false; if (ui.query.isNotBlank()) doSearch() },
                        label = { Text("YouTube") },
                    )
                }
            }
        },
        bottomBar = { if (ui.title != null) MiniPlayer(ui) },
    ) { pad ->
        Box(
            Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            LazyColumn(Modifier.fillMaxSize()) {
                items(ui.results, key = { it.url }) { t -> ResultRow(t, onPlay, onQueue) }
            }
            if (ui.suggestions.isNotEmpty()) {
                Surface(
                    tonalElevation = 6.dp,
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                ) {
                    LazyColumn {
                        items(ui.suggestions) { s ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onQueryChange(s)
                                        doSearch()
                                    }
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Filled.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(14.dp))
                                Text(s, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
            if (ui.loading) {
                LinearProgressIndicator(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                )
            }
            if (ui.results.isEmpty() && !ui.loading && ui.suggestions.isEmpty()) {
                Text(
                    "Tape un titre ou un artiste puis Entrée, colle un lien YouTube,\nou partage une vidéo depuis l'app YouTube vers BgTube.\n\nLa musique continue écran éteint.",
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(32.dp),
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun ResultRow(t: Track, onPlay: (Track) -> Unit, onQueue: (Track) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onPlay(t) }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = t.thumb,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(6.dp)),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            Text(
                listOf(t.artist, formatDuration(t.durationSec)).filter { it.isNotBlank() }.joinToString(" • "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onQueue(t) }) { Icon(Icons.Filled.Add, "Ajouter à la file") }
    }
}

@Composable
fun MiniPlayer(ui: UiState) {
    val p = ui.player ?: return
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(p) {
        while (true) {
            pos = p.currentPosition
            dur = p.duration.coerceAtLeast(0L)
            delay(500)
        }
    }

    Surface(tonalElevation = 4.dp) {
        Column(
            Modifier
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = ui.artwork,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(6.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(ui.title ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        ui.artist ?: "",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = { p.seekToPrevious() }) { Text("⏮", fontSize = 22.sp) }
                TextButton(onClick = {
                    if (p.isPlaying) p.pause() else {
                        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                        if (p.playbackState == Player.STATE_IDLE) p.prepare()
                        p.play()
                    }
                }) { Text(if (ui.playing) "⏸" else "▶", fontSize = 22.sp) }
                TextButton(onClick = { p.seekToNext() }) { Text("⏭", fontSize = 22.sp) }
            }
            ui.error?.let {
                Text(
                    "⚠ $it",
                    color = Color(0xFFFF8A80),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 6.dp),
                )
            }
            if (dur > 0) {
                Slider(
                    value = if (dragging) dragPos else pos.coerceIn(0L, dur).toFloat(),
                    onValueChange = { dragging = true; dragPos = it },
                    onValueChangeFinished = { p.seekTo(dragPos.toLong()); pos = dragPos.toLong(); dragging = false },
                    valueRange = 0f..dur.toFloat(),
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(formatDuration(pos / 1000).ifEmpty { "0:00" }, style = MaterialTheme.typography.labelSmall)
                    Text(formatDuration(dur / 1000), style = MaterialTheme.typography.labelSmall)
                }
            }
        }
    }
}

fun formatDuration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
