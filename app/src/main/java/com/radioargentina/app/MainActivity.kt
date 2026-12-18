package com.radioargentina.app

import android.Manifest
import android.app.SearchManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.radioargentina.app.ui.RadioScreen
import kotlinx.coroutines.launch

/** What the UI needs to know about the player. */
data class NowPlaying(
    val mediaId: String = "",
    val station: String = "",
    val title: String = "",
    val isPlaying: Boolean = false,
    val buffering: Boolean = false,
    val error: String? = null,
) {
    val stationId: String? get() = PlaybackService.stationIdOf(mediaId)
    val active: Boolean get() = mediaId.isNotEmpty()
}

class MainActivity : ComponentActivity() {

    private var controllerFuture: ListenableFuture<MediaController>? = null
    private val controller: MediaController?
        get() = controllerFuture?.takeIf { it.isDone && !it.isCancelled }?.let { runCatching { it.get() }.getOrNull() }

    private val nowPlaying = mutableStateOf(NowPlaying())
    private var pendingSearch: String? = null

    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Radio.init(this)
        if (savedInstanceState == null) takeVoiceSearch(intent)
        lifecycleScope.launch { Radio.ensureLoaded() }

        // Android 13+: the playback notification (lock screen controls) needs this permission.
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        setContent {
            RadioScreen(
                nowPlaying = nowPlaying.value,
                onPlay = ::play,
                onToggle = ::togglePlay,
                onNext = { controller?.run { seekToNext(); play() } },
                onPrevious = { controller?.run { seekToPrevious(); play() } },
                onRefresh = { lifecycleScope.launch { Radio.ensureLoaded(force = true) } },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeVoiceSearch(intent)
        playPendingSearch()
    }

    private fun takeVoiceSearch(intent: Intent?) {
        if (intent?.action == MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH) {
            pendingSearch = intent.getStringExtra(SearchManager.QUERY).orEmpty()
        }
    }

    /** Runs once the player is connected; the service picks the best match (or the last station). */
    private fun playPendingSearch() {
        val query = pendingSearch ?: return
        val c = controller ?: return
        pendingSearch = null
        val request = MediaItem.RequestMetadata.Builder().setSearchQuery(query).build()
        c.setMediaItem(MediaItem.Builder().setRequestMetadata(request).build())
        c.prepare()
        c.play()
    }

    override fun onStart() {
        super.onStart()
        val token = SessionToken(this, ComponentName(this, PlaybackService::class.java))
        val future = MediaController.Builder(this, token).buildAsync()
        controllerFuture = future
        future.addListener({
            val c = controller ?: return@addListener
            c.addListener(object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) = refresh(player)
            })
            refresh(c)
            playPendingSearch()
        }, ContextCompat.getMainExecutor(this))
    }

    override fun onStop() {
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    private fun refresh(p: Player) {
        val item: MediaItem? = p.currentMediaItem
        val station = item?.let { PlaybackService.stationIdOf(it.mediaId) }?.let { Radio.byId(it) }
        val meta: MediaMetadata = p.mediaMetadata
        val title = meta.title?.toString().orEmpty().takeIf { it != station?.name }.orEmpty()
        nowPlaying.value = NowPlaying(
            mediaId = item?.mediaId.orEmpty(),
            station = station?.name ?: item?.mediaMetadata?.title?.toString().orEmpty(),
            title = title,
            isPlaying = p.isPlaying,
            buffering = p.playbackState == Player.STATE_BUFFERING,
            error = p.playerError?.let { describe(it) },
        )
    }

    private fun describe(e: PlaybackException): String = when (e.errorCode) {
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "No connection — retrying…"
        PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
        PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> "This station is off the air. Try another one."
        else -> "Can't play this station (${e.errorCodeName})"
    }

    private fun play(listId: String, station: Station) {
        val c = controller ?: return
        c.setMediaItems(listOf(MediaItem.Builder().setMediaId("$listId|${station.id}").build()))
        c.prepare()
        c.play()
    }

    private fun togglePlay() {
        val c = controller ?: return
        when {
            c.mediaItemCount == 0 -> Radio.lastPlayed()?.let { play(Radio.LIST_RECENT, it) }
            c.isPlaying -> c.pause()
            else -> {
                if (c.playbackState == Player.STATE_IDLE) c.prepare()
                // Live radio: rejoin "now" instead of resuming from where it was paused.
                c.seekToDefaultPosition()
                c.play()
            }
        }
    }
}
