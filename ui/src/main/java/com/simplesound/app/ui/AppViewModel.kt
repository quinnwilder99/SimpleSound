package com.simplesound.app.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.simplesound.app.data.DEFAULT_PLAYLISTS_TAB_SORT
import com.simplesound.app.data.DEFAULT_PLAYLIST_SORT
import com.simplesound.app.data.MusicRepository
import com.simplesound.app.data.RescanSummary
import com.simplesound.app.data.SettingsStore
import com.simplesound.app.data.model.EdgeBarSide
import com.simplesound.app.data.model.Playlist
import com.simplesound.app.data.model.PlaylistKind
import com.simplesound.app.data.model.SortOption
import com.simplesound.app.data.model.Tab
import com.simplesound.app.data.model.TabSetting
import com.simplesound.app.data.model.Track
import com.simplesound.app.data.sortPlaylists
import com.simplesound.core.theme.AccentColor
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject

/**
 * App-wide ViewModel. Bridges the [SettingsStore] (accent, tab config) and the
 * [MusicRepository] (library, playlists, favorites) to the Compose UI, and exposes
 * the small set of mutations wired up in v0.1.
 */
@HiltViewModel
class AppViewModel
    @Inject
    constructor(
        private val settings: SettingsStore,
        private val repository: MusicRepository,
    ) : ViewModel() {
        private val accentLoaded = CompletableDeferred<Unit>()
        private val tabSettingsLoaded = CompletableDeferred<Unit>()

        val accent: StateFlow<AccentColor> = settings.accent.stateWithLoaded(AccentColor.Default, accentLoaded)

        val tabSettings: StateFlow<List<TabSetting>> =
            settings.tabSettings.stateWithLoaded(Tab.Default.map { TabSetting(it, true) }, tabSettingsLoaded)

        /**
         * False until the first frame can show the user's own accent, tabs, playlists
         * and library rather than defaults and empty lists that visibly snap into place
         * a moment later. MainActivity keeps the system splash up until then, capped at
         * [STARTUP_HOLD_MAX_MS] so a slow disk can never stall the app.
         */
        val startupReady: StateFlow<Boolean> =
            flow {
                withTimeoutOrNull(STARTUP_HOLD_MAX_MS) {
                    runCatching {
                        accentLoaded.await()
                        tabSettingsLoaded.await()
                        repository.awaitRestored()
                        repository.awaitLibraryLoaded()
                    }
                }
                emit(true)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

        /**
         * Like stateIn(Eagerly), but completes [loaded] only after the stored value has
         * been published, so [startupReady] can never be true while a default still shows.
         */
        private fun <T> Flow<T>.stateWithLoaded(
            initial: T,
            loaded: CompletableDeferred<Unit>,
        ): StateFlow<T> {
            val state = MutableStateFlow(initial)
            viewModelScope.launch {
                collect {
                    state.value = it
                    loaded.complete(Unit)
                }
            }
            return state.asStateFlow()
        }

        /** The user's last-chosen sort order on the Tracks tab (persisted). */
        val tracksSort =
            settings.tracksSort
                .stateIn(viewModelScope, SharingStarted.Eagerly, SortOption.DATE_ADDED)

        /** Crossfade duration in seconds (0 = off); the fade itself runs in PlaybackService. */
        val crossfadeSeconds =
            settings.crossfadeSeconds
                .stateIn(viewModelScope, SharingStarted.Eagerly, 0)

        /** Whether crossfades skip silence and leave album segues gapless. */
        val crossfadeSmart =
            settings.crossfadeSmart
                .stateIn(viewModelScope, SharingStarted.Eagerly, true)

        /** Whether the lock-screen edge control bar replaces the default Android media
         *  notification; true by default. The overlay itself lives in PlaybackService. */
        val edgeControlBarEnabled =
            settings.edgeBarEnabled
                .stateIn(viewModelScope, SharingStarted.Eagerly, true)

        /** Which edge the bar docks to; [EdgeBarSide.RIGHT] by default. */
        val edgeControlBarSide =
            settings.edgeBarSide
                .stateIn(viewModelScope, SharingStarted.Eagerly, EdgeBarSide.Default)

        // Repository-backed library flows.
        val tracks = repository.tracks
        val userPlaylists = repository.userPlaylists
        val favoriteTrackIds = repository.favoriteTrackIds

        /** The Playlists tab's sort (persisted); the Favorites tab follows it too. */
        val playlistsTabSort =
            settings.playlistsTabSort
                .stateIn(viewModelScope, SharingStarted.Eagerly, DEFAULT_PLAYLISTS_TAB_SORT)

        /** User playlists in the Playlists tab's chosen order. */
        val sortedUserPlaylists: StateFlow<List<Playlist>> =
            combine(userPlaylists, playlistsTabSort, ::sortPlaylists)
                .stateIn(viewModelScope, SharingStarted.Eagerly, userPlaylists.value)

        /**
         * The Favorites tab: "Favorite tracks" pinned first, then the hearted
         * playlists in the same order the Playlists tab shows them.
         */
        val favoritesTabPlaylists: StateFlow<List<Playlist>> =
            combine(repository.favoritesTabPlaylists, playlistsTabSort) { tab, sort ->
                val (pinned, hearted) = tab.partition { it.kind != PlaylistKind.USER }
                pinned + sortPlaylists(hearted, sort)
            }.stateIn(viewModelScope, SharingStarted.Eagerly, repository.favoritesTabPlaylists.value)

        /** The playlist playback was last started from; the Favorites carousel opens on it. */
        suspend fun lastPlayedPlaylistId(): String? = settings.lastPlayedPlaylistId.first()

        fun setLastPlayedPlaylist(playlistId: String) =
            viewModelScope.launch { settings.setLastPlayedPlaylistId(playlistId) }

        /**
         * Temporarily hide the global persistent mini player. Set to `true` by screens
         * that present their own bottom-aligned overlay UI (e.g. multi-selection action
         * bars or modal dialogs) so the mini player can't intercept touches on top of
         * them. Any screen that turns this on MUST turn it back off when its overlay
         * disappears (and on exit) so the mini player is restored for the rest of the app.
         */
        private val _miniPlayerHidden = MutableStateFlow(false)
        val miniPlayerHidden: StateFlow<Boolean> = _miniPlayerHidden.asStateFlow()

        fun setMiniPlayerHidden(hidden: Boolean) {
            _miniPlayerHidden.value = hidden
        }

        fun loadDeviceLibrary(context: Context) {
            viewModelScope.launch(Dispatchers.IO) {
                repository.loadDeviceLibrary(context)
            }
        }

        private val _rescanState = MutableStateFlow<RescanState>(RescanState.Idle)

        /** Progress/outcome of the Settings "Re-scan library" action. */
        val rescanState: StateFlow<RescanState> = _rescanState.asStateFlow()

        fun rescanLibrary(context: Context) {
            if (_rescanState.value == RescanState.Running) return
            _rescanState.value = RescanState.Running
            val appContext = context.applicationContext
            viewModelScope.launch(Dispatchers.IO) {
                val summary = runCatching { repository.rescanDeviceLibrary(appContext) }.getOrNull()
                _rescanState.value = if (summary != null) RescanState.Done(summary) else RescanState.Failed
            }
        }

        /** Forgets the last outcome (leaving Settings); a running re-scan carries on. */
        fun clearRescanResult() {
            if (_rescanState.value != RescanState.Running) _rescanState.value = RescanState.Idle
        }

        // ---- Settings mutations ----
        fun setAccent(accent: AccentColor) = viewModelScope.launch { settings.setAccent(accent) }

        fun setTabSettings(list: List<TabSetting>) =
            viewModelScope.launch {
                // Tracks can never be disabled.
                val safe = list.map { if (it.tab.isMandatory) it.copy(enabled = true) else it }
                settings.setTabSettings(safe)
            }

        fun setTracksSort(option: SortOption) = viewModelScope.launch { settings.setTracksSort(option) }

        fun setPlaylistsTabSort(option: SortOption) = viewModelScope.launch { settings.setPlaylistsTabSort(option) }

        fun setCrossfadeSeconds(seconds: Int) = viewModelScope.launch { settings.setCrossfadeSeconds(seconds) }

        fun setCrossfadeSmart(enabled: Boolean) = viewModelScope.launch { settings.setCrossfadeSmart(enabled) }

        fun setEdgeControlBarEnabled(enabled: Boolean) = viewModelScope.launch { settings.setEdgeBarEnabled(enabled) }

        fun setEdgeControlBarSide(side: EdgeBarSide) = viewModelScope.launch { settings.setEdgeBarSide(side) }

        /**
         * In-memory cache of each playlist's last-known sort option. Seeding new
         * [playlistSort] StateFlows from here (instead of an unconditional
         * [DEFAULT_PLAYLIST_SORT]) avoids a one-frame flash of the default sort
         * when a playlist was last sorted by Custom order — which previously made
         * the list visibly jump whenever the detail screen was reopened.
         */
        private val playlistSortCache = mutableMapOf<String, SortOption>()

        /**
         * The user's last-chosen sort for a specific playlist (persisted per playlist).
         * The returned [StateFlow] is seeded from [playlistSortCache] when a cached
         * value exists, falling back to [default] only on the very first open. The
         * cache is kept in sync by [setPlaylistSort] and by collection of the
         * underlying persisted flow, so subsequent recompositions reuse the
         * last-applied sort instead of resetting to the default.
         *
         * [default] lets a computed playlist (e.g. "Most played"/"Recently played")
         * open sorted by its natural, already-meaningful order ([SortOption.CUSTOM_ORDER],
         * which [MusicRepository.sortPlaylistTracks] passes through unchanged when no
         * custom order has been saved) instead of [DEFAULT_PLAYLIST_SORT] — otherwise
         * "Most played" would render sorted by date-added on first open, silently
         * discarding the play-count order it exists to show.
         *
         * Each call launches a new eager collector in [viewModelScope] that lives
         * for the ViewModel's lifetime, so callers MUST `remember(playlistId)` the
         * returned flow rather than invoking this directly in a composable body —
         * otherwise every recomposition leaks another collector.
         */
        fun playlistSort(
            playlistId: String,
            default: SortOption = DEFAULT_PLAYLIST_SORT,
        ): StateFlow<SortOption> {
            val seed = playlistSortCache[playlistId] ?: default
            return settings.playlistSort(playlistId, default)
                .onEach { playlistSortCache[playlistId] = it }
                .stateIn(viewModelScope, SharingStarted.Eagerly, seed)
        }

        fun setPlaylistSort(
            playlistId: String,
            option: SortOption,
        ) = viewModelScope.launch {
            playlistSortCache[playlistId] = option
            settings.setPlaylistSort(playlistId, option)
        }

        // ---- Library / playlist passthroughs ----
        fun sortedTracks(option: SortOption) = repository.sortedTracks(option)

        fun sortTracks(
            tracks: List<Track>,
            option: SortOption,
        ) = repository.sortTracks(tracks, option)

        fun sortPlaylistTracks(
            playlistId: String,
            tracks: List<Track>,
            option: SortOption,
        ) = repository.sortPlaylistTracks(playlistId, tracks, option)

        /**
         * Persist an explicit new track ordering for [playlistId] as its custom order.
         * [orderedTrackIds] is expected to be the playlist's full, current track-id
         * list in the order the user just dragged them into.
         */
        fun setPlaylistCustomOrder(
            playlistId: String,
            orderedTrackIds: List<Long>,
        ) = repository.setCustomOrder(playlistId, orderedTrackIds)

        fun searchTracks(query: String) = repository.searchTracks(query)

        fun isFavorite(trackId: Long) = repository.isFavorite(trackId)

        fun toggleFavoriteTrack(trackId: Long) = repository.toggleFavoriteTrack(trackId)

        fun toggleFavoritePlaylist(id: String) = repository.toggleFavoritePlaylist(id)

        fun createPlaylist(
            name: String,
            trackIds: List<Long> = emptyList(),
        ) = repository.createPlaylist(name, trackIds)

        fun renamePlaylist(
            id: String,
            name: String,
        ) = repository.renamePlaylist(id, name)

        fun setPlaylistCover(
            id: String,
            uri: String?,
        ) = repository.setPlaylistCover(id, uri)

        fun addTracksToPlaylist(
            id: String,
            ids: List<Long>,
        ) = repository.addTracksToPlaylist(id, ids)

        fun removeTracksFromPlaylist(
            id: String,
            ids: List<Long>,
        ) = repository.removeTracksFromPlaylist(id, ids)

        fun deletePlaylist(id: String) = repository.deletePlaylist(id)

        fun deleteTrack(trackId: Long) = repository.deleteTrack(trackId)

        fun deleteTracks(trackIds: List<Long>) = repository.deleteTracks(trackIds)

        fun updateTrackTags(
            trackId: Long,
            title: String,
            artist: String,
            album: String,
        ) = repository.updateTrackTags(trackId, title, artist, album)

        fun reorderPlaylists(orderedIds: List<String>) = repository.reorderPlaylists(orderedIds)

        fun nativePlaylists() = repository.nativePlaylists()

        fun playlistById(id: String) = repository.playlistById(id)

        fun tracksByIds(ids: List<Long>) = repository.tracksByIds(ids)
    }

/** See [AppViewModel.rescanState]. */
sealed interface RescanState {
    data object Idle : RescanState

    data object Running : RescanState

    data class Done(val summary: RescanSummary) : RescanState

    data object Failed : RescanState
}

private const val STARTUP_HOLD_MAX_MS = 800L
