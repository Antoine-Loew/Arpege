package fr.bgtube

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

const val HISTORY = "__history"

enum class Screen(val label: String, val icon: ImageVector) {
    HOME("Accueil", Icons.Filled.Home),
    SEARCH("Recherche", Icons.Filled.Search),
    LIBRARY("Bibliothèque", Icons.AutoMirrored.Filled.List),
}

class UiState {
    var screen by mutableStateOf(Screen.HOME)
    var query by mutableStateOf("")
    var music by mutableStateOf(true)
    var results by mutableStateOf<List<Track>>(emptyList())
    var hasMore by mutableStateOf(false)
    var loadingMore by mutableStateOf(false)
    var suggestions by mutableStateOf<List<String>>(emptyList())
    var loading by mutableStateOf(false)

    var recos by mutableStateOf<List<Track>>(emptyList())
    var mixes by mutableStateOf<List<Mix>>(emptyList())
    var openMix by mutableStateOf<Mix?>(null)
    var recosLoading by mutableStateOf(false)
    var recosLoaded = false

    var openPlaylist by mutableStateOf<String?>(null)
    var pickFor by mutableStateOf<Track?>(null)
    var notifOff by mutableStateOf(false)
    var showImport by mutableStateOf(false)
    var problem by mutableStateOf<String?>(null)
    var update by mutableStateOf<Updater.Release?>(null)
    var updateProgress by mutableStateOf<Float?>(null)
    var report by mutableStateOf<String?>(null)
    var importStatus by mutableStateOf<String?>(null)
    var importFraction by mutableStateOf<Float?>(null)

    var player by mutableStateOf<Player?>(null)
    var current by mutableStateOf<Track?>(null)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    var repeat by mutableStateOf(Player.REPEAT_MODE_OFF)
    var error by mutableStateOf<String?>(null)
}

class Actions(
    val play: (List<Track>, Int) -> Unit,
    val shuffle: (List<Track>) -> Unit,
    val playNext: (Track) -> Unit,
    val enqueue: (Track) -> Unit,
    val search: () -> Unit,
    val queryChange: (String) -> Unit,
    val refreshRecos: () -> Unit,
    val ensureRecos: () -> Unit,
    val openNotifSettings: () -> Unit,
    val pickImportFile: () -> Unit,
    val checkUpdate: () -> Unit,
    val startUpdate: () -> Unit,
    val dismissUpdate: () -> Unit,
    val openReport: () -> Unit,
    val dismissProblem: () -> Unit,
    val copyReport: () -> Unit,
    val shareReport: () -> Unit,
    val discover: () -> Unit,
    val next: () -> Unit,
    val loadMore: () -> Unit,
    val cacheSize: () -> Long,
    val setCacheMb: (Int) -> Unit,
    val clearCache: () -> Unit,
    val previous: () -> Unit,
    val backup: () -> Unit,
    val restore: () -> Unit,
    val importLink: (String) -> Unit,
)

// ============================================================================
// Structure
// ============================================================================

@Composable
fun AppRoot(ui: UiState, a: Actions) {
    BackHandler(enabled = ui.openPlaylist != null) { ui.openPlaylist = null }
    BackHandler(enabled = ui.openMix != null && ui.screen == Screen.HOME) { ui.openMix = null }
    BackHandler(enabled = ui.openPlaylist == null && ui.screen != Screen.HOME) { ui.screen = Screen.HOME }

    Scaffold(
        topBar = { SearchHeader(ui, a) },
        bottomBar = {
            Column {
                if (ui.current != null) MiniPlayer(ui, a)
                NavigationBar {
                    Screen.entries.forEach { s ->
                        NavigationBarItem(
                            selected = ui.screen == s,
                            onClick = {
                                if (ui.screen == s && s == Screen.LIBRARY) ui.openPlaylist = null
                                if (ui.screen == s && s == Screen.HOME) ui.openMix = null
                                ui.screen = s
                            },
                            icon = { Icon(s.icon, null) },
                            label = { Text(s.label) },
                        )
                    }
                }
            }
        },
    ) { pad ->
        Box(
            Modifier
                .padding(pad)
                .fillMaxSize()
        ) {
            when (ui.screen) {
                Screen.HOME -> HomeScreen(ui, a)
                Screen.SEARCH -> SearchScreen(ui, a)
                Screen.LIBRARY -> LibraryScreen(ui, a)
            }
            if (ui.suggestions.isNotEmpty()) Suggestions(ui, a)
            if (ui.loading) {
                LinearProgressIndicator(
                    Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                )
            }
        }
    }

    ui.pickFor?.let { t -> PlaylistPicker(t) { ui.pickFor = null } }
    if (ui.showImport) ImportDialog(ui, a)
    ui.report?.let { ReportDialog(it, ui, a) }
    ui.update?.let { UpdateDialog(it, ui, a) }
}

@Composable
fun SearchHeader(ui: UiState, a: Actions) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val doSearch = { keyboard?.hide(); focus.clearFocus(); a.search() }
    Column(
        Modifier
            .statusBarsPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        OutlinedTextField(
            value = ui.query,
            onValueChange = a.queryChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            placeholder = { Text("Titre, artiste ou lien YouTube") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { doSearch() }),
            leadingIcon = { Icon(Icons.Filled.Search, null) },
            trailingIcon = {
                if (ui.query.isNotEmpty()) {
                    IconButton(onClick = { a.queryChange("") }) { Icon(Icons.Filled.Clear, "Effacer") }
                }
            },
        )
        if (ui.screen == Screen.SEARCH) {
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
    }
}

@Composable
fun Suggestions(ui: UiState, a: Actions) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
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
                            a.queryChange(s)
                            keyboard?.hide()
                            focus.clearFocus()
                            a.search()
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

// ============================================================================
// Accueil : récents, recos perso, plus écoutés
// ============================================================================

@Composable
fun HomeScreen(ui: UiState, a: Actions) {
    LaunchedEffect(Unit) { a.ensureRecos() }

    val openMix = ui.openMix
    if (openMix != null) {
        MixScreen(openMix, ui, a)
        return
    }

    val stats = Library.stats
    val recent = remember(stats) { stats.values.sortedByDescending { it.lastPlayed }.take(15) }
    val top = remember(stats) { stats.values.filter { it.count >= 2 }.sortedByDescending { it.count }.take(10) }

    LazyColumn(Modifier.fillMaxSize()) {
        ui.problem?.let { p ->
            item {
                Card(
                    Modifier
                        .padding(12.dp)
                        .fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Arpège s'est arrêté de façon inattendue", fontWeight = FontWeight.Bold)
                        Text(p, style = MaterialTheme.typography.bodySmall)
                        Row {
                            TextButton(onClick = a.openReport) { Text("Voir le rapport") }
                            TextButton(onClick = a.dismissProblem) { Text("Ignorer") }
                        }
                    }
                }
            }
        }
        if (ui.notifOff) {
            item {
                Card(
                    Modifier
                        .padding(12.dp)
                        .fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Notifications désactivées", fontWeight = FontWeight.Bold)
                        Text(
                            "Active-les pour avoir le lecteur dans la barre du haut et sur l'écran verrouillé.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        TextButton(onClick = a.openNotifSettings) { Text("Activer") }
                    }
                }
            }
        }

        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Lecture auto")
                    Text(
                        "Enchaîne sur des sons similaires quand la file est finie",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = Library.autoplay, onCheckedChange = { Library.updateAutoplay(it) })
            }
        }

        item {
            Card(
                Modifier
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .fillMaxWidth()
                    .clickable(enabled = !ui.loading, onClick = a.discover)
            ) {
                Row(
                    Modifier
                        .background(Brush.linearGradient(listOf(Color(0xFF7B2FF7), Color(0xFFFF5C77))))
                        .padding(16.dp)
                        .fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("🎲", fontSize = 28.sp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Découverte", color = Color.White, fontWeight = FontWeight.Bold)
                        Text(
                            "Des artistes que tu n'as jamais écoutés, proches de tes goûts",
                            color = Color.White.copy(alpha = 0.85f),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Icon(Icons.Filled.PlayArrow, null, tint = Color.White)
                }
            }
        }

        if (recent.isNotEmpty()) {
            item { SectionTitle("Écoutés récemment") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(recent, key = { _, s -> s.track.url }) { i, s ->
                        TrackCard(s.track) { a.play(recent.map { it.track }, i) }
                    }
                }
            }
        }

        if (ui.mixes.size > 1 || (ui.mixes.size == 1 && !ui.recosLoading)) {
            item { SectionTitle("Tes mixes") }
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(ui.mixes, key = { _, m -> m.id }) { i, m ->
                        MixCard(m, i) { ui.openMix = m }
                    }
                }
            }
        }

        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Pour toi", Modifier.weight(1f))
                if (ui.recos.isNotEmpty()) TextButton(onClick = { a.play(ui.recos, 0) }) { Text("Tout lire") }
                IconButton(onClick = a.refreshRecos) { Icon(Icons.Filled.Refresh, "Rafraîchir") }
            }
        }
        if (ui.recosLoading) {
            item {
                LinearProgressIndicator(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
        } else if (ui.recos.isEmpty()) {
            item {
                Text(
                    "Écoute quelques sons (ou like-en) et tes recommandations apparaîtront ici.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }
        itemsIndexed(ui.recos, key = { _, t -> "reco" + t.url }) { i, t ->
            TrackRow(t, ui, a, onClick = { a.play(ui.recos, i) })
        }

        if (top.isNotEmpty()) {
            item { SectionTitle("Tes plus écoutés") }
            itemsIndexed(top, key = { _, s -> "top" + s.track.url }) { i, s ->
                TrackRow(s.track, ui, a, extra = "${s.count} écoutes", onClick = { a.play(top.map { it.track }, i) })
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

private val mixColors = listOf(
    Color(0xFFFF5C77) to Color(0xFF7B2FF7),
    Color(0xFF00C9A7) to Color(0xFF0061A8),
    Color(0xFFFFB547) to Color(0xFFE5446D),
    Color(0xFF7F7FD5) to Color(0xFF86A8E7),
    Color(0xFF43E97B) to Color(0xFF1B6E4A),
)

@Composable
fun MixCard(m: Mix, index: Int, onClick: () -> Unit) {
    val (c1, c2) = mixColors[index % mixColors.size]
    Column(
        Modifier
            .width(150.dp)
            .clickable(onClick = onClick)
    ) {
        Box(
            Modifier
                .size(150.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Brush.linearGradient(listOf(c1, c2))),
        ) {
            AsyncImage(
                model = m.tracks.firstOrNull()?.thumb,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.35f,
                modifier = Modifier.fillMaxSize(),
            )
            Text(
                m.name,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(10.dp),
            )
        }
        Text(
            m.subtitle,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
fun MixScreen(m: Mix, ui: UiState, a: Actions) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { ui.openMix = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
                }
                Column(Modifier.weight(1f)) {
                    Text(m.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "D'après : ${m.subtitle}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        item { PlayButtons(m.tracks, a) }
        itemsIndexed(m.tracks, key = { _, t -> t.url }) { i, t ->
            TrackRow(t, ui, a, onClick = { a.play(m.tracks, i) })
        }
    }
}

// ============================================================================
// Recherche
// ============================================================================

@Composable
fun SearchScreen(ui: UiState, a: Actions) {
    if (ui.results.isEmpty()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (!ui.loading) {
                Text(
                    "Tape un titre ou un artiste puis Entrée,\ncolle un lien YouTube,\nou partage une vidéo depuis l'app YouTube vers Arpège.",
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(32.dp),
                )
            }
        }
        return
    }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    // Défilement infini : à 5 titres de la fin, on charge la page suivante
    val nearEnd by remember {
        androidx.compose.runtime.derivedStateOf {
            val last = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            last >= listState.layoutInfo.totalItemsCount - 5
        }
    }
    LaunchedEffect(nearEnd, ui.results.size, ui.hasMore) {
        if (nearEnd && ui.hasMore) a.loadMore()
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState) {
        items(ui.results, key = { it.url }) { t ->
            // Un résultat se lance seul ; la lecture auto enchaîne ensuite sur des sons similaires
            TrackRow(t, ui, a, onClick = { a.play(listOf(t), 0) })
        }
        if (ui.hasMore || ui.loadingMore) {
            item(key = "chargement") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    contentAlignment = Alignment.Center,
                ) { CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp) }
            }
        }
    }
}

// ============================================================================
// Bibliothèque : likes, playlists, historique
// ============================================================================

@Composable
fun LibraryScreen(ui: UiState, a: Actions) {
    val open = ui.openPlaylist
    if (open == HISTORY) {
        HistoryScreen(ui, a)
        return
    }
    val opened = open?.let { id -> Library.playlists.firstOrNull { it.id == id } }
    if (opened != null) {
        PlaylistScreen(opened, ui, a)
        return
    }

    var creating by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Ta bibliothèque", Modifier.weight(1f))
                TextButton(onClick = { ui.showImport = true }) { Text("Importer") }
                TextButton(onClick = { creating = true }) {
                    Icon(Icons.Filled.Add, null)
                    Spacer(Modifier.width(4.dp))
                    Text("Playlist")
                }
            }
        }
        ui.importStatus?.let { status ->
            item {
                Card(
                    Modifier
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(status)
                        Spacer(Modifier.height(8.dp))
                        val f = ui.importFraction
                        if (f != null) {
                            LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth())
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
        if (Library.playlists.size <= 1 && Library.likes.tracks.isEmpty() && ui.importStatus == null) {
            item {
                Card(
                    Modifier
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .clickable { ui.showImport = true }
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("Récupère tes likes YouTube Music", fontWeight = FontWeight.Bold)
                        Text(
                            "Importe-les une fois pour avoir tes sons ici et de meilleures recos dès le départ.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        items(Library.playlists, key = { it.id }) { p ->
            LibraryRow(
                icon = if (p.id == Library.LIKES) Icons.Filled.Favorite else Icons.AutoMirrored.Filled.List,
                title = p.name,
                subtitle = "${p.tracks.size} titre" + if (p.tracks.size > 1) "s" else "",
                thumb = p.tracks.firstOrNull()?.thumb,
            ) { ui.openPlaylist = p.id }
        }
        item {
            LibraryRow(
                icon = Icons.Filled.DateRange,
                title = "Historique",
                subtitle = Library.stats.size.let { n -> "$n titre${if (n > 1) "s" else ""} écouté${if (n > 1) "s" else ""}" },
                thumb = null,
            ) { ui.openPlaylist = HISTORY }
        }
        item { SectionTitle("Données mobiles") }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text("Qualité audio en 4G/5G")
                Text(
                    "En Wi-Fi c'est toujours la meilleure qualité. ~1 Mo par minute en Max, ~0,5 Mo en Éco.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Éco ~70 kb/s", "Normale ~128", "Max ~160").forEachIndexed { i, label ->
                        FilterChip(
                            selected = Library.mobileQuality == i,
                            onClick = { Library.updateMobileQuality(i) },
                            label = { Text(label) },
                        )
                    }
                }
            }
        }
        item {
            var size by remember { mutableLongStateOf(-1L) }
            LaunchedEffect(Unit) {
                while (true) {
                    size = withContext(Dispatchers.IO) { a.cacheSize() }
                    delay(3000)
                }
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "Cache audio : " + (if (size < 0) "…" else "%.0f Mo".format(size / 1_048_576.0)) +
                            " / " + cacheLabel(Library.cacheMb)
                    )
                    Text(
                        "Les sons déjà écoutés (boucle, playlists, historique) sont relus sans réseau",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = a.clearCache) { Text("Vider") }
            }
            Row(
                Modifier
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AudioCache.SIZES_MB.forEach { mb ->
                    FilterChip(
                        selected = Library.cacheMb == mb,
                        onClick = { a.setCacheMb(mb) },
                        label = { Text(cacheLabel(mb)) },
                    )
                }
            }
        }
        item { SectionTitle("Version") }
        item {
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Arpège v0.${Updater.currentVersion(ctx)} — les mises à jour viennent de GitHub, " +
                        "vérifiées (empreinte + signature) avant installation.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = a.checkUpdate) { Text("Vérifier") }
            }
        }
        item { SectionTitle("Diagnostic") }
        item {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Journal des événements, plantages et raisons d'arrêt données par Android. " +
                        "Reste sur le téléphone ; tu peux le copier pour signaler un bug.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = a.openReport) { Text("Rapport") }
            }
        }
        item { SectionTitle("Tes données") }
        item {
            Text(
                "Tout est stocké uniquement sur ce téléphone. Fais une sauvegarde de temps en temps " +
                    "(ou avant de changer de téléphone).",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(onClick = a.backup) { Text("Sauvegarder") }
                OutlinedButton(onClick = a.restore) { Text("Restaurer") }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (creating) {
        NameDialog(
            title = "Nouvelle playlist",
            onDismiss = { creating = false },
            onOk = { name ->
                Library.createPlaylist(name)
                creating = false
            },
        )
    }
}

@Composable
fun PlaylistScreen(p: Playlist, ui: UiState, a: Actions) {
    var confirmDelete by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { ui.openPlaylist = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
                }
                Text(
                    p.name,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (p.id != Library.LIKES) {
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Supprimer") }
                }
            }
        }
        item { PlayButtons(p.tracks, a) }
        if (p.tracks.isEmpty()) {
            item {
                Text(
                    if (p.id == Library.LIKES) "Appuie sur ⋮ → « J'aime » sur un titre (ou le ♥ du lecteur) pour le retrouver ici."
                    else "Vide pour l'instant. Sur un titre : ⋮ → « Ajouter à une playlist… »",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        itemsIndexed(p.tracks, key = { _, t -> t.url }) { i, t ->
            TrackRow(t, ui, a, onClick = { a.play(p.tracks, i) }, fromPlaylist = p.id)
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Supprimer « ${p.name} » ?") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    ui.openPlaylist = null
                    Library.deletePlaylist(p.id)
                }) { Text("Supprimer") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Annuler") } },
        )
    }
}

@Composable
fun HistoryScreen(ui: UiState, a: Actions) {
    val stats = Library.stats
    val recent = remember(stats) { stats.values.sortedByDescending { it.lastPlayed } }
    var confirmClear by remember { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { ui.openPlaylist = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour")
                }
                Text("Historique", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (recent.isNotEmpty()) {
                    IconButton(onClick = { confirmClear = true }) { Icon(Icons.Filled.Delete, "Effacer") }
                }
            }
        }
        itemsIndexed(recent, key = { _, s -> s.track.url }) { i, s ->
            TrackRow(
                s.track, ui, a,
                extra = if (s.count > 1) "${s.count} écoutes" else null,
                onClick = { a.play(recent.map { it.track }, i) },
            )
        }
    }
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Effacer l'historique ?") },
            text = { Text("Les recos repartiront de zéro (tes likes et playlists sont gardés).") },
            confirmButton = {
                TextButton(onClick = { confirmClear = false; Library.clearHistory() }) { Text("Effacer") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Annuler") } },
        )
    }
}

@Composable
fun PlayButtons(tracks: List<Track>, a: Actions) {
    Row(
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(onClick = { a.play(tracks, 0) }, enabled = tracks.isNotEmpty()) {
            Icon(Icons.Filled.PlayArrow, null)
            Spacer(Modifier.width(4.dp))
            Text("Lire")
        }
        OutlinedButton(onClick = { a.shuffle(tracks) }, enabled = tracks.isNotEmpty()) {
            Text("🔀  Aléatoire")
        }
    }
}

// ============================================================================
// Éléments
// ============================================================================

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.Bold,
        modifier = modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp),
    )
}

@Composable
fun TrackCard(t: Track, onClick: () -> Unit) {
    Column(
        Modifier
            .width(120.dp)
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = t.thumb,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(120.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Text(t.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text(
            t.artist,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun TrackRow(
    t: Track,
    ui: UiState,
    a: Actions,
    onClick: () -> Unit,
    extra: String? = null,
    fromPlaylist: String? = null,
) {
    var menu by remember { mutableStateOf(false) }
    val liked = Library.isLiked(t.url)
    val isCurrent = ui.current?.url == t.url

    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 12.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AsyncImage(
            model = t.thumb,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                t.title,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                color = if (isCurrent) MaterialTheme.colorScheme.primary else Color.Unspecified,
            )
            Text(
                listOf(t.artist, formatDuration(t.durationSec), extra ?: "")
                    .filter { it.isNotBlank() }
                    .joinToString(" • "),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (liked) {
            Icon(
                Icons.Filled.Favorite, "Liké",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp),
            )
        }
        Box {
            IconButton(onClick = { menu = true }) { Icon(Icons.Filled.MoreVert, "Options") }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Lire juste après") }, onClick = { menu = false; a.playNext(t) })
                DropdownMenuItem(text = { Text("Ajouter à la file") }, onClick = { menu = false; a.enqueue(t) })
                DropdownMenuItem(
                    text = { Text(if (liked) "Retirer des titres likés" else "J'aime") },
                    onClick = { menu = false; Library.toggleLike(t) },
                )
                DropdownMenuItem(text = { Text("Ajouter à une playlist…") }, onClick = { menu = false; ui.pickFor = t })
                if (fromPlaylist != null && fromPlaylist != Library.LIKES) {
                    DropdownMenuItem(
                        text = { Text("Retirer de cette playlist") },
                        onClick = { menu = false; Library.removeFrom(fromPlaylist, t.url) },
                    )
                }
            }
        }
    }
}

@Composable
fun LibraryRow(icon: ImageVector, title: String, subtitle: String, thumb: String?, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null) {
                AsyncImage(
                    model = thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
    }
}

@Composable
fun PlaylistPicker(t: Track, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Ajouter à une playlist") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Library.playlists.forEach { p ->
                    Text(
                        p.name,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                Library.addTo(p.id, t)
                                onDismiss()
                            }
                            .padding(vertical = 12.dp),
                    )
                }
                HorizontalDivider()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        placeholder = { Text("Nouvelle playlist") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        enabled = name.isNotBlank(),
                        onClick = {
                            val id = Library.createPlaylist(name.trim())
                            Library.addTo(id, t)
                            onDismiss()
                        },
                    ) { Icon(Icons.Filled.Add, "Créer") }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
    )
}

@Composable
fun ImportDialog(ui: UiState, a: Actions) {
    var link by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = { ui.showImport = false },
        title = { Text("Importer depuis YouTube Music") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text("Tes likes", fontWeight = FontWeight.Bold)
                Text(
                    "Ils sont privés : le plus simple est l'export officiel de Google (Takeout).\n" +
                        "1. Va sur takeout.google.com → « Tout désélectionner »\n" +
                        "2. Coche « YouTube et YouTube Music », puis dans « Toutes les données YouTube incluses » " +
                        "ne garde que « playlists »\n" +
                        "3. Crée l'export : tu reçois un mail avec un .zip (quelques minutes)\n" +
                        "4. Télécharge-le et choisis-le ici (le .zip directement, ou juste le .csv des likes)",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Tes likes vont dans « Titres likés », tes autres playlists sont recréées.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                Button(onClick = a.pickImportFile, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Choisir le fichier Takeout")
                }

                HorizontalDivider(Modifier.padding(vertical = 12.dp))

                Text("Une playlist publique", fontWeight = FontWeight.Bold)
                Text(
                    "Colle le lien d'une playlist publique ou non répertoriée (YouTube ou YouTube Music).",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = link,
                    onValueChange = { link = it },
                    singleLine = true,
                    placeholder = { Text("https://music.youtube.com/playlist?list=…") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                )
                TextButton(
                    onClick = { a.importLink(link) },
                    enabled = link.contains("list="),
                ) { Text("Importer la playlist") }
            }
        },
        confirmButton = { TextButton(onClick = { ui.showImport = false }) { Text("Fermer") } },
    )
}

@Composable
fun UpdateDialog(rel: Updater.Release, ui: UiState, a: Actions) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val progress = ui.updateProgress
    AlertDialog(
        onDismissRequest = { if (progress == null) a.dismissUpdate() },
        title = { Text("Mise à jour disponible") },
        text = {
            Column {
                Text(
                    "${rel.name} est disponible (tu as la v0.${Updater.currentVersion(ctx)}). " +
                        "Téléchargement d'environ ${(rel.sizeBytes / 1_048_576.0).let { "%.0f".format(it) }} Mo ; " +
                        "tes likes, playlists et historique sont gardés."
                )
                if (progress != null) {
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text("${(progress * 100).toInt()} %", style = MaterialTheme.typography.labelSmall)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = a.startUpdate, enabled = progress == null) { Text("Mettre à jour") }
        },
        dismissButton = {
            TextButton(onClick = a.dismissUpdate, enabled = progress == null) { Text("Plus tard") }
        },
    )
}

@Composable
fun ReportDialog(text: String, ui: UiState, a: Actions) {
    AlertDialog(
        onDismissRequest = { ui.report = null },
        title = { Text("Rapport de diagnostic") },
        text = {
            Text(
                text,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace),
                modifier = Modifier
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
            )
        },
        confirmButton = {
            Row {
                TextButton(onClick = a.copyReport) { Text("Copier") }
                TextButton(onClick = a.shareReport) { Text("Partager") }
            }
        },
        dismissButton = { TextButton(onClick = { ui.report = null }) { Text("Fermer") } },
    )
}

@Composable
fun NameDialog(title: String, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                placeholder = { Text("Nom") },
            )
        },
        confirmButton = {
            TextButton(onClick = { onOk(name.trim()) }, enabled = name.isNotBlank()) { Text("Créer") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annuler") } },
    )
}

// ============================================================================
// Mini lecteur
// ============================================================================

@Composable
fun MiniPlayer(ui: UiState, a: Actions) {
    val p = ui.player ?: return
    val cur = ui.current ?: return
    var pos by remember { mutableLongStateOf(0L) }
    var dur by remember { mutableLongStateOf(0L) }
    var dragging by remember { mutableStateOf(false) }
    var dragPos by remember { mutableFloatStateOf(0f) }
    val liked = Library.isLiked(cur.url)

    LaunchedEffect(p) {
        while (true) {
            pos = p.currentPosition
            dur = p.duration.coerceAtLeast(0L)
            delay(500)
        }
    }

    Surface(tonalElevation = 4.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            // Ligne 1 : pochette, titre / artiste (toute la largeur restante), j'aime
            Row(verticalAlignment = Alignment.CenterVertically) {
                AsyncImage(
                    model = cur.thumb,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(6.dp)),
                )
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(cur.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        cur.artist,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(onClick = { Library.toggleLike(cur) }) {
                    Icon(
                        if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                        "J'aime",
                        tint = if (liked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            ui.error?.let {
                Text(
                    "⚠ $it",
                    color = Color(0xFFFF8A80),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            if (dur > 0) {
                Slider(
                    value = if (dragging) dragPos else pos.coerceIn(0L, dur).toFloat(),
                    onValueChange = { dragging = true; dragPos = it },
                    onValueChangeFinished = {
                        p.seekTo(dragPos.toLong())
                        pos = dragPos.toLong()
                        dragging = false
                    },
                    valueRange = 0f..dur.toFloat(),
                    modifier = Modifier.height(28.dp),
                )
            }
            // Ligne 2 : temps écoulé, commandes au centre, durée
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (dur > 0) formatDuration(pos / 1000).ifEmpty { "0:00" } else "",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.width(44.dp),
                )
                Row(
                    Modifier.weight(1f),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = a.previous) {
                        Icon(painterResource(R.drawable.ic_previous), "Précédent", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(
                        onClick = {
                            if (p.isPlaying) p.pause() else {
                                if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
                                if (p.playbackState == Player.STATE_IDLE) p.prepare()
                                p.play()
                            }
                        },
                        modifier = Modifier.semantics { contentDescription = if (ui.playing) "Pause" else "Lecture" },
                    ) {
                        if (ui.buffering) {
                            CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 3.dp)
                        } else {
                            Icon(
                                painterResource(if (ui.playing) R.drawable.ic_pause else R.drawable.ic_play),
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(34.dp),
                            )
                        }
                    }
                    IconButton(onClick = a.next) {
                        Icon(painterResource(R.drawable.ic_next), "Suivant", tint = MaterialTheme.colorScheme.primary)
                    }
                    IconButton(
                        onClick = {
                            // Désactivé -> répéter la file / playlist -> répéter le titre -> désactivé
                            p.repeatMode = when (p.repeatMode) {
                                Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                else -> Player.REPEAT_MODE_OFF
                            }
                        },
                        modifier = Modifier.semantics {
                            contentDescription = when (ui.repeat) {
                                Player.REPEAT_MODE_ONE -> "Répéter : ce titre"
                                Player.REPEAT_MODE_ALL -> "Répéter : la file"
                                else -> "Répéter : non"
                            }
                        },
                    ) {
                        Icon(
                            painterResource(if (ui.repeat == Player.REPEAT_MODE_ONE) R.drawable.ic_repeat_one else R.drawable.ic_repeat),
                            null,
                            tint = if (ui.repeat == Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                            else MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(
                    if (dur > 0) formatDuration(dur / 1000) else "",
                    style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(44.dp),
                )
            }
        }
    }
}

fun cacheLabel(mb: Int) = if (mb >= 1000) "${mb / 1000} Go" else "$mb Mo"

fun formatDuration(sec: Long): String {
    if (sec <= 0) return ""
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}
