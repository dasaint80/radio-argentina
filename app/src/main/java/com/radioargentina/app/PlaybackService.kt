package com.radioargentina.app

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch

/**
 * Plays the streams and publishes a media library that both the phone UI and Android Auto browse.
 * A media id is either a list id (a folder) or "<listId>|<stationId>" (a station inside a list),
 * so that next/previous on the steering wheel moves through the list the station was picked from.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {

    private lateinit var player: ExoPlayer
    private var session: MediaLibrarySession? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var retries = 0

    override fun onCreate() {
        super.onCreate()
        Radio.init(this)

        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(Radio.USER_AGENT)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(DefaultDataSource.Factory(this, http))
                    .setLoadErrorHandlingPolicy(PatientRetryPolicy()),
            )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus= */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.pauseAtEndOfMediaItems = true
        player.addListener(PlayerEvents())

        val openApp = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, StationSkipPlayer(player), LibraryCallback())
            .setSessionActivity(openApp)
            .build()

        scope.launch { Radio.ensureLoaded() }
        // Tell the car when these lists change while it is connected.
        scope.launch {
            Radio.favorites.collect { session?.notifyChildrenChanged(Radio.LIST_FAV, it.size, null) }
        }
        scope.launch {
            Radio.recent.collect { session?.notifyChildrenChanged(Radio.LIST_RECENT, it.size, null) }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep playing when the app is swiped away; stop the service if nothing is playing.
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        session?.release()
        session = null
        player.release()
        super.onDestroy()
    }

    // ---- player behaviour --------------------------------------------------------------------

    /**
     * Live streams have no "start" to go back to, so previous/next always change station
     * (a plain player would seek to the start of the live window instead of going back).
     */
    private class StationSkipPlayer(p: Player) : ForwardingPlayer(p) {
        override fun seekToPrevious() {
            if (hasPreviousMediaItem()) seekToPreviousMediaItem() else seekToDefaultPosition()
            ensurePlaying()
        }

        override fun seekToNext() {
            if (hasNextMediaItem()) seekToNextMediaItem()
            ensurePlaying()
        }

        private fun ensurePlaying() {
            if (playbackState == Player.STATE_IDLE) prepare()
        }

        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon()
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .build()

        override fun isCommandAvailable(command: Int): Boolean =
            command == Player.COMMAND_SEEK_TO_PREVIOUS || command == Player.COMMAND_SEEK_TO_NEXT ||
                super.isCommandAvailable(command)
    }

    /**
     * Keeps retrying inside the player while the signal is gone (about 10 minutes), so it stays
     * "buffering" and Android doesn't demote the service. Client errors (4xx) fail straight away.
     */
    private class PatientRetryPolicy : DefaultLoadErrorHandlingPolicy(MAX_LOAD_RETRIES) {
        override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val e = info.exception
            if (e is HttpDataSource.InvalidResponseCodeException && e.responseCode in 400..499) return C.TIME_UNSET
            return super.getRetryDelayMsFor(info)
        }
    }

    /** Recovers from errors and dropped connections, shows song titles, records what was played. */
    private inner class PlayerEvents : Player.Listener {
        private var readyAt = 0L

        override fun onPlayerError(error: PlaybackException) {
            if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                player.seekToDefaultPosition()
                player.prepare()
                return
            }
            if (retries < MAX_RETRIES) {
                retries++
                // prepare() keeps the play/pause state, so a station paused meanwhile stays paused.
                handler.postDelayed({ if (player.playerError != null) player.prepare() }, 2_000L * retries)
            }
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_READY) {
                retries = 0
                readyAt = SystemClock.elapsedRealtime()
            }
        }

        /** The server closed the stream: rejoin the same station instead of moving to the next one. */
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (playWhenReady || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) return
            val delay = if (SystemClock.elapsedRealtime() - readyAt > 10_000) 0L else 3_000L
            handler.postDelayed({
                player.seekToDefaultPosition()
                player.prepare()
                player.play()
            }, delay)
        }

        /** The item's own title hides the stream's song title, so copy the song into the item. */
        override fun onMetadata(metadata: Metadata) {
            for (i in 0 until metadata.length()) {
                val song = (metadata.get(i) as? IcyInfo)?.title?.trim() ?: continue
                val item = player.currentMediaItem ?: return
                val title = song.ifEmpty { item.mediaMetadata.station?.toString().orEmpty() }
                if (title == item.mediaMetadata.title?.toString()) continue
                player.replaceMediaItem(
                    player.currentMediaItemIndex,
                    item.buildUpon()
                        .setMediaMetadata(item.mediaMetadata.buildUpon().setTitle(title).build())
                        .build(),
                )
            }
        }

        override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
            retries = 0
            handler.removeCallbacksAndMessages(null)
            if (player.playbackState == Player.STATE_IDLE && player.playerError != null) player.prepare()
            val station = item?.let { stationIdOf(it.mediaId) }?.let { Radio.byId(it) } ?: return
            Radio.markPlayed(station)
            scope.launch { Radio.countClick(station) }
        }
    }

    // ---- media library (phone UI + Android Auto) ---------------------------------------------

    private inner class LibraryCallback : MediaLibrarySession.Callback {

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val extras = Bundle().apply {
                putBoolean(SEARCH_SUPPORTED, true)
                putBoolean(CONTENT_STYLE_SUPPORTED, true)
                putInt(CONTENT_STYLE_BROWSABLE_HINT, CONTENT_STYLE_LIST)
                putInt(CONTENT_STYLE_PLAYABLE_HINT, CONTENT_STYLE_LIST)
            }
            val rootParams = LibraryParams.Builder().setExtras(extras).build()
            return Futures.immediateFuture(LibraryResult.ofItem(folder(ROOT_ID, "Radio Argentina"), rootParams))
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            Radio.ensureLoaded()
            val items = when (parentId) {
                ROOT_ID -> listOf(
                    // Android Auto shows the first four root folders as tabs.
                    folder(Radio.LIST_FAV, "Favorites"),
                    folder(Radio.LIST_POPULAR, "Popular"),
                    folder(Radio.LIST_PROVINCES, "Provinces"),
                    folder(Radio.LIST_RECENT, "Recent"),
                )
                Radio.LIST_PROVINCES -> Radio.provinces().map { (name, count) ->
                    folder(Radio.PROVINCE_PREFIX + name, name, "$count stations")
                }
                else -> Radio.list(parentId).map { playable(it, parentId) }
            }
            LibraryResult.ofItemList(items.page(page, pageSize), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            Radio.ensureLoaded()
            val item = resolve(mediaId)
            if (item != null) LibraryResult.ofItem(item, null)
            else LibraryResult.ofError<MediaItem>(SessionError.ERROR_BAD_VALUE)
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            scope.launch {
                Radio.ensureLoaded()
                session.notifySearchResultChanged(browser, query, Radio.search(query).size, params)
            }
            return Futures.immediateFuture(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            Radio.ensureLoaded()
            val listId = "${Radio.LIST_SEARCH}:$query"
            LibraryResult.ofItemList(Radio.search(query).map { playable(it, listId) }.page(page, pageSize), params)
        }

        /** Expands one picked station into its whole list, so next/previous work. */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            Radio.ensureLoaded()
            if (mediaItems.size == 1) expand(mediaItems[0])
            else {
                val items = mediaItems.mapNotNull { resolve(it.mediaId) }
                MediaSession.MediaItemsWithStartPosition(
                    items, startIndex.coerceIn(0, (items.size - 1).coerceAtLeast(0)), C.TIME_UNSET,
                )
            }
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            Radio.ensureLoaded()
            mediaItems.mapNotNull { req ->
                val q = req.requestMetadata.searchQuery
                if (req.mediaId.isEmpty() && q != null) {
                    Radio.search(q).firstOrNull()?.let { playable(it, "${Radio.LIST_SEARCH}:$q") }
                } else resolve(req.mediaId)
            }.toMutableList()
        }

        /** Play button with nothing loaded (car Bluetooth, Android Auto start): resume last station. */
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            Radio.ensureLoaded()
            val last = Radio.lastPlayed() ?: Radio.popular().first()
            expand(MediaItem.Builder().setMediaId("${Radio.LIST_RECENT}|${last.id}").build())
        }
    }

    private fun expand(req: MediaItem): MediaSession.MediaItemsWithStartPosition {
        val query = req.requestMetadata.searchQuery
        if (req.mediaId.isEmpty() && query != null) {
            // Voice: "play Radio Mitre" / "play radio" (empty query = last station or most popular).
            val listId = "${Radio.LIST_SEARCH}:$query"
            val found = if (query.isBlank()) emptyList() else Radio.search(query)
            if (found.isNotEmpty()) {
                return MediaSession.MediaItemsWithStartPosition(found.map { playable(it, listId) }, 0, C.TIME_UNSET)
            }
            val fallback = Radio.lastPlayed() ?: Radio.popular().firstOrNull()
                ?: return MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
            return expand(MediaItem.Builder().setMediaId("${Radio.LIST_RECENT}|${fallback.id}").build())
        }
        val listId = req.mediaId.substringBeforeLast('|', "")
        val stationId = stationIdOf(req.mediaId)
        var list = Radio.list(listId)
        var index = list.indexOfFirst { it.id == stationId }
        if (index < 0) {
            val station = stationId?.let { Radio.byId(it) }
                ?: return MediaSession.MediaItemsWithStartPosition(emptyList(), 0, C.TIME_UNSET)
            list = listOf(station)
            index = 0
        }
        return MediaSession.MediaItemsWithStartPosition(list.map { playable(it, listId) }, index, C.TIME_UNSET)
    }

    private fun resolve(mediaId: String): MediaItem? {
        val stationId = stationIdOf(mediaId)
        if (stationId != null) {
            val listId = mediaId.substringBeforeLast('|')
            return Radio.byId(stationId)?.let { playable(it, listId) }
        }
        return when {
            mediaId == ROOT_ID -> folder(ROOT_ID, "Radio Argentina")
            mediaId == Radio.LIST_FAV -> folder(mediaId, "Favorites")
            mediaId == Radio.LIST_POPULAR -> folder(mediaId, "Popular")
            mediaId == Radio.LIST_PROVINCES -> folder(mediaId, "Provinces")
            mediaId == Radio.LIST_RECENT -> folder(mediaId, "Recent")
            mediaId.startsWith(Radio.PROVINCE_PREFIX) -> folder(mediaId, mediaId.removePrefix(Radio.PROVINCE_PREFIX))
            else -> null
        }
    }

    companion object {
        private const val MAX_RETRIES = 6
        private const val MAX_LOAD_RETRIES = 120
        const val ROOT_ID = "root"

        // Android Auto browse/search hints (androidx.media.utils.MediaConstants values).
        private const val SEARCH_SUPPORTED = "android.media.browse.SEARCH_SUPPORTED"
        private const val CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"
        private const val CONTENT_STYLE_BROWSABLE_HINT = "android.media.browse.CONTENT_STYLE_BROWSABLE_HINT"
        private const val CONTENT_STYLE_PLAYABLE_HINT = "android.media.browse.CONTENT_STYLE_PLAYABLE_HINT"
        private const val CONTENT_STYLE_LIST = 1

        fun stationIdOf(mediaId: String): String? =
            if ('|' in mediaId) mediaId.substringAfterLast('|').ifEmpty { null } else null

        fun playable(s: Station, listId: String): MediaItem {
            val meta = MediaMetadata.Builder()
                // PlayerEvents.onMetadata swaps the title for the current song; artist keeps the station.
                .setTitle(s.name)
                .setArtist(s.name)
                .setSubtitle(s.subtitle)
                .setStation(s.name)
                .setIsBrowsable(false)
                .setIsPlayable(true)
                .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
            if (s.favicon.startsWith("http")) meta.setArtworkUri(android.net.Uri.parse(s.favicon))
            return MediaItem.Builder()
                .setMediaId("$listId|${s.id}")
                .setUri(s.url)
                .apply { if (s.hls) setMimeType(MimeTypes.APPLICATION_M3U8) }
                .setMediaMetadata(meta.build())
                .build()
        }

        fun folder(id: String, title: String, subtitle: String? = null): MediaItem =
            MediaItem.Builder()
                .setMediaId(id)
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(title)
                        .setSubtitle(subtitle)
                        .setIsBrowsable(true)
                        .setIsPlayable(false)
                        .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                        .build(),
                )
                .build()

        private fun <T> List<T>.page(page: Int, pageSize: Int): List<T> {
            if (pageSize <= 0 || pageSize == Int.MAX_VALUE) return this
            val from = page.toLong() * pageSize
            if (from >= size) return emptyList()
            return subList(from.toInt(), minOf(size, from.toInt() + pageSize))
        }
    }
}
