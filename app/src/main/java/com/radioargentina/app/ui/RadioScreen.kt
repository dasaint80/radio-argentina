package com.radioargentina.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.radioargentina.app.NowPlaying
import com.radioargentina.app.Radio
import com.radioargentina.app.Station

private val Celeste = Color(0xFF74ACDF)
private val Sun = Color(0xFFF6B40E)

private val colors = darkColorScheme(
    primary = Celeste,
    onPrimary = Color(0xFF0E1621),
    secondary = Sun,
    background = Color(0xFF0E1621),
    surface = Color(0xFF0E1621),
    surfaceVariant = Color(0xFF1B2735),
    primaryContainer = Color(0xFF1F3A55),
)

private enum class Tab(val label: String, val listId: String) {
    FAV("Favorites", Radio.LIST_FAV),
    POPULAR("Popular", Radio.LIST_POPULAR),
    PROVINCES("Provinces", Radio.LIST_PROVINCES),
    RECENT("Recent", Radio.LIST_RECENT),
    ALL("All A–Z", Radio.LIST_ALL),
}

@Composable
fun RadioScreen(
    nowPlaying: NowPlaying,
    onPlay: (listId: String, station: Station) -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onPrevious: () -> Unit,
    onRefresh: () -> Unit,
) {
    val stations by Radio.stations.collectAsStateWithLifecycle()
    val favorites by Radio.favorites.collectAsStateWithLifecycle()
    val recent by Radio.recent.collectAsStateWithLifecycle()
    val loading by Radio.loading.collectAsStateWithLifecycle()
    val loadError by Radio.error.collectAsStateWithLifecycle()

    var tab by rememberSaveable { mutableStateOf(if (Radio.favorites.value.isEmpty()) Tab.POPULAR else Tab.FAV) }
    var province by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }

    val provinces = remember(stations) { Radio.provinces() }
    val provinceName = province ?: provinces.firstOrNull()?.first
    val listId = when {
        query.isNotBlank() -> "${Radio.LIST_SEARCH}:${query.trim()}"
        tab == Tab.PROVINCES -> Radio.PROVINCE_PREFIX + (provinceName ?: "")
        else -> tab.listId
    }
    val list = remember(listId, stations, favorites, recent) { Radio.list(listId) }
    val listState = rememberLazyListState()
    LaunchedEffect(listId) { listState.scrollToItem(0) }

    MaterialTheme(colorScheme = colors) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "Radio Argentina",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = Celeste,
                        modifier = Modifier.weight(1f),
                    )
                    if (loading) {
                        CircularProgressIndicator(Modifier.size(24.dp).padding(2.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(12.dp))
                    } else {
                        IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Refresh station list") }
                    }
                }

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    placeholder = { Text("Search ${stations.size} stations") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, "Clear") }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                )

                if (query.isBlank()) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(Tab.entries) { t ->
                            FilterChip(
                                selected = tab == t,
                                onClick = { tab = t },
                                label = { Text(if (t == Tab.FAV) "${t.label} (${favorites.size})" else t.label) },
                            )
                        }
                    }
                    if (tab == Tab.PROVINCES) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(provinces) { (name, count) ->
                                FilterChip(
                                    selected = name == provinceName,
                                    onClick = { province = name },
                                    label = { Text("$name ($count)") },
                                )
                            }
                        }
                    }
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val empty = when {
                        list.isNotEmpty() -> null
                        loadError != null && stations.isEmpty() -> loadError
                        stations.isEmpty() -> "Loading stations…"
                        query.isNotBlank() -> "No station matches “${query.trim()}”."
                        tab == Tab.FAV -> "No favorites yet.\nTap ☆ next to a station to keep it here — they also show up first in Android Auto."
                        tab == Tab.RECENT -> "Stations you play will show up here."
                        else -> "Nothing here."
                    }
                    if (empty != null) {
                        Text(
                            empty,
                            modifier = Modifier.align(Alignment.Center).padding(32.dp),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                            items(list, key = { it.id }) { s ->
                                StationRow(
                                    station = s,
                                    playing = s.id == nowPlaying.stationId,
                                    favorite = favorites.any { it.id == s.id },
                                    onClick = { onPlay(listId, s) },
                                    onStar = { Radio.toggleFavorite(s) },
                                )
                                HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
                            }
                        }
                    }
                }

                PlayerBar(nowPlaying, onToggle, onNext, onPrevious)
            }
        }
    }
}

@Composable
private fun StationRow(
    station: Station,
    playing: Boolean,
    favorite: Boolean,
    onClick: () -> Unit,
    onStar: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 68.dp)
            .background(if (playing) MaterialTheme.colorScheme.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (playing) {
            Icon(Icons.Filled.Equalizer, "Playing", tint = Celeste, modifier = Modifier.padding(end = 12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                station.name,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (station.subtitle.isNotEmpty()) {
                Text(
                    station.subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        IconButton(onClick = onStar, modifier = Modifier.size(56.dp)) {
            Icon(
                if (favorite) Icons.Filled.Star else Icons.Filled.StarBorder,
                if (favorite) "Remove from favorites" else "Add to favorites",
                tint = if (favorite) Sun else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(30.dp),
            )
        }
    }
}

/** Large controls, easy to hit at a glance. */
@Composable
private fun PlayerBar(np: NowPlaying, onToggle: () -> Unit, onNext: () -> Unit, onPrevious: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    if (np.active) np.station else "Pick a station",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val line = np.error ?: when {
                    np.buffering -> "Connecting…"
                    np.title.isNotEmpty() -> np.title
                    np.isPlaying -> "Live"
                    np.active -> "Paused"
                    else -> ""
                }
                if (line.isNotEmpty()) {
                    Text(
                        line,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (np.error != null) Sun else MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onPrevious, enabled = np.active, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Filled.SkipPrevious, "Previous station", Modifier.size(36.dp))
            }
            FilledIconButton(
                onClick = onToggle,
                modifier = Modifier.size(68.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = Celeste),
            ) {
                if (np.buffering) {
                    CircularProgressIndicator(Modifier.size(32.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 3.dp)
                } else {
                    Icon(
                        if (np.isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        if (np.isPlaying) "Pause" else "Play",
                        Modifier.size(42.dp),
                    )
                }
            }
            IconButton(onClick = onNext, enabled = np.active, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Filled.SkipNext, "Next station", Modifier.size(36.dp))
            }
        }
    }
}
