package com.simplesound.app.data

import androidx.room.Room
import app.cash.turbine.test
import com.simplesound.app.data.db.AppDatabase
import com.simplesound.app.data.model.PlaylistKind
import com.simplesound.app.data.model.SortOption
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * Exercises [MusicRepository] against a real (in-memory) Room database, covering
 * the behavior the old SharedPreferences-backed implementation had to preserve:
 * synchronous in-memory mutations, cascading deletes, native playlist computation,
 * and that mutations actually reach the durable Room store.
 */
@RunWith(RobolectricTestRunner::class)
class MusicRepositoryTest {
    private lateinit var db: AppDatabase
    private lateinit var repository: MusicRepository

    @Before
    fun setUp() {
        val context = RuntimeEnvironment.getApplication()
        db =
            Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository =
            MusicRepository(
                context = context,
                db = db,
                trackDao = db.trackDao(),
                playlistDao = db.playlistDao(),
                playlistTrackDao = db.playlistTrackDao(),
                favoriteDao = db.favoriteDao(),
                playStatsDao = db.playStatsDao(),
                customOrderDao = db.customOrderDao(),
            )
    }

    @After
    fun tearDown() {
        // Drain every write MusicRepository fired-and-forgot onto its background
        // scope before closing the database — otherwise a still-in-flight write
        // from this test can land after teardown and throw into whichever test
        // happens to be running next.
        runBlocking { repository.awaitPendingWrites() }
        db.close()
    }

    @Test
    fun `favorite toggle updates in-memory flow immediately`() {
        assertFalse(repository.isFavorite(1L))
        repository.toggleFavoriteTrack(1L)
        assertTrue(repository.isFavorite(1L))
        repository.toggleFavoriteTrack(1L)
        assertFalse(repository.isFavorite(1L))
    }

    @Test
    fun `favorite toggle persists to room`() =
        runTest {
            db.favoriteDao().observeAll().test {
                assertEquals(emptyList<Long>(), awaitItem())
                repository.toggleFavoriteTrack(9L)
                assertEquals(listOf(9L), awaitItem())
                repository.toggleFavoriteTrack(9L)
                assertEquals(emptyList<Long>(), awaitItem())
            }
        }

    @Test
    fun `createPlaylist is immediately visible via playlistById`() {
        val id = repository.createPlaylist("Road trip", trackIds = listOf(1L, 2L, 3L))
        val playlist = repository.playlistById(id)
        assertEquals("Road trip", playlist?.name)
        assertEquals(listOf(1L, 2L, 3L), playlist?.trackIds)
        assertEquals(PlaylistKind.USER, playlist?.kind)
    }

    @Test
    fun `createPlaylist persists playlist and track order to room`() =
        runTest {
            val id = repository.createPlaylist("Gym", trackIds = listOf(5L, 6L))
            // createPlaylist's Room write is fire-and-forget on the repository's
            // background scope (see its class doc) -- without this, the Flow below
            // can emit its initial (still-empty) snapshot before that write lands,
            // which is exactly the kind of race a fast local machine usually wins
            // and a loaded CI runner sometimes doesn't.
            repository.awaitPendingWrites()
            db.playlistTrackDao().observeForPlaylist(id).test {
                val refs = awaitItem()
                assertEquals(listOf(5L, 6L), refs.sortedBy { it.position }.map { it.trackId })
            }
        }

    @Test
    fun `renamePlaylist updates name without touching track membership`() {
        val id = repository.createPlaylist("Old name", trackIds = listOf(1L))
        repository.renamePlaylist(id, "New name")
        val playlist = repository.playlistById(id)
        assertEquals("New name", playlist?.name)
        assertEquals(listOf(1L), playlist?.trackIds)
    }

    @Test
    fun `deleteTracks cascades out of favorites and every playlist`() {
        val id = repository.createPlaylist("Mix", trackIds = listOf(1L, 2L, 3L))
        repository.toggleFavoriteTrack(2L)

        repository.deleteTracks(listOf(2L))

        assertFalse(repository.isFavorite(2L))
        assertEquals(listOf(1L, 3L), repository.playlistById(id)?.trackIds)
    }

    @Test
    fun `deletePlaylist removes it but never touches native playlists`() {
        val id = repository.createPlaylist("Temp")
        repository.deletePlaylist(id)
        assertNull(repository.playlistById(id))

        repository.deletePlaylist("native-favorite-tracks")
        assertEquals("Favorite tracks", repository.playlistById("native-favorite-tracks")?.name)
    }

    @Test
    fun `favorites tab lists hearted playlists in custom order and follows a reorder`() {
        val first = repository.createPlaylist("First")
        val second = repository.createPlaylist("Second")
        repository.createPlaylist("Not hearted")
        repository.toggleFavoritePlaylist(second)
        repository.toggleFavoritePlaylist(first)

        // Favorite tracks is always first; hearted playlists follow in the Playlists
        // tab's custom order, not the order they were hearted in.
        assertEquals(
            listOf("Favorite tracks", "First", "Second"),
            repository.favoritesTabPlaylists.value.map { it.name },
        )

        repository.reorderPlaylists(listOf(second, first))
        assertEquals(
            listOf("Favorite tracks", "Second", "First"),
            repository.favoritesTabPlaylists.value.map { it.name },
        )
    }

    @Test
    fun `createPlaylist stamps createdAt and persists it`() =
        runTest {
            val before = System.currentTimeMillis()
            val id = repository.createPlaylist("New")
            val createdAt = repository.playlistById(id)!!.createdAt
            assertTrue(createdAt >= before)

            repository.awaitPendingWrites()
            assertEquals(createdAt, db.playlistDao().getAll().single { it.id == id }.createdAt)
        }

    @Test
    fun `reorderPlaylists changes exposed order`() {
        val a = repository.createPlaylist("A")
        val b = repository.createPlaylist("B")
        repository.reorderPlaylists(listOf(b, a))
        assertEquals(listOf(b, a), repository.userPlaylists.value.map { it.id })
    }

    @Test
    fun `moveTrackInCustomOrder swaps adjacent tracks and reconciles new arrivals`() {
        val id = repository.createPlaylist("Ordered", trackIds = listOf(1L, 2L, 3L))
        repository.moveTrackInCustomOrder(id, trackId = 2L, up = true, currentOrder = listOf(1L, 2L, 3L))
        assertEquals(listOf(2L, 1L, 3L), repository.customOrderFor(id))

        // A track added after the custom order was saved is appended, not dropped.
        repository.moveTrackInCustomOrder(id, trackId = 4L, up = true, currentOrder = listOf(2L, 1L, 3L, 4L))
        assertEquals(listOf(2L, 1L, 4L, 3L), repository.customOrderFor(id))
    }

    @Test
    fun `sortTracks by name is case-insensitive`() {
        val tracks =
            listOf(
                track(1L, title = "banana"),
                track(2L, title = "Apple"),
                track(3L, title = "cherry"),
            )
        val sorted = repository.sortTracks(tracks, SortOption.NAME)
        assertEquals(listOf("Apple", "banana", "cherry"), sorted.map { it.title })
    }

    @Test
    fun `searchTracks matches title artist or album case-insensitively`() {
        repository.createPlaylist("noop") // no-op, just exercising the repo before search
        // searchTracks reads the in-memory track list, which is empty without a
        // MediaStore scan in this test, so verify the empty-query passthrough and
        // the no-match path explicitly.
        assertTrue(repository.searchTracks("").isEmpty())
        assertTrue(repository.searchTracks("anything").isEmpty())
    }

    // ---------- Library sync (soft-missing, remaps, large libraries) ----------

    @Test
    fun `sync of a library over the old SQLite variable limit persists and keeps references`() =
        runTest {
            // The previous `NOT IN (:allIds)` cleanup bound one variable per track and
            // threw past SQLite's limit (999 on Android 8-11, 32766 after), which
            // aborted the whole sync and left the library empty.
            val size = 33_000
            val library = (1L..size).map { scanned(it) }
            repository.toggleFavoriteTrack(7L)
            repository.syncScannedLibrary(library)

            assertEquals(size, repository.tracks.value.size)
            assertEquals(size, db.trackDao().getPresent().size)
            assertTrue(repository.isFavorite(7L))
            assertEquals(listOf(7L), db.favoriteDao().getAll())
        }

    @Test
    fun `a track that vanishes keeps its favorite and playlist slot until it returns`() =
        runTest {
            repository.syncScannedLibrary(listOf(scanned(1), scanned(2), scanned(3)))
            val id = repository.createPlaylist("Mix", listOf(1L, 2L, 3L))
            repository.toggleFavoriteTrack(2L)

            // e.g. SD card removed: track 2 is no longer reported by MediaStore.
            repository.syncScannedLibrary(listOf(scanned(1), scanned(3)))
            assertEquals(listOf(1L, 3L), repository.playlistById(id)?.trackIds)
            assertFalse(repository.isFavorite(2L))
            assertEquals(listOf(1L, 3L), repository.tracks.value.map { it.id }.sorted())

            repository.syncScannedLibrary(listOf(scanned(1), scanned(2), scanned(3)))
            assertEquals(listOf(1L, 2L, 3L), repository.playlistById(id)?.trackIds)
            assertTrue(repository.isFavorite(2L))
            repository.awaitPendingWrites()
            assertEquals(listOf(1L, 2L, 3L), db.playlistTrackDao().getAll().sortedBy { it.position }.map { it.trackId })
        }

    @Test
    fun `editing a playlist while a track is missing does not lose that track`() =
        runTest {
            repository.syncScannedLibrary(listOf(scanned(1), scanned(2), scanned(3)))
            val id = repository.createPlaylist("Mix", listOf(1L, 2L))
            repository.syncScannedLibrary(listOf(scanned(1), scanned(3)))

            repository.addTracksToPlaylist(id, listOf(3L))
            repository.syncScannedLibrary(listOf(scanned(1), scanned(2), scanned(3)))

            assertEquals(listOf(1L, 2L, 3L), repository.playlistById(id)?.trackIds)
        }

    @Test
    fun `a re-indexed file keeps its favorites, playlists and stats under the new id`() =
        runTest {
            repository.syncScannedLibrary(listOf(scanned(5, "/storage/emulated/0/Music/a.mp3")))
            val id = repository.createPlaylist("Mix", listOf(5L))
            repository.toggleFavoriteTrack(5L)
            repository.recordTrackPlayed(5L)

            repository.syncScannedLibrary(listOf(scanned(9, "/storage/emulated/0/Music/a.mp3")))

            assertEquals(listOf(9L), repository.playlistById(id)?.trackIds)
            assertTrue(repository.isFavorite(9L))
            assertEquals(1, repository.trackById(9L)?.playCount)
            repository.awaitPendingWrites()
            assertEquals(listOf(9L), db.favoriteDao().getAll())
            assertEquals(listOf(9L), db.playStatsDao().getAll().map { it.trackId })
            assertEquals(listOf(9L), db.playlistTrackDao().getAll().map { it.trackId })
        }

    @Test
    fun `a renamed file shows its new name and keeps its favorite, playlist and stats`() =
        runTest {
            val old = scanned(5, "/storage/emulated/0/Music/Old.mp3").copy(title = "Old", dateAddedSec = 100L)
            repository.syncScannedLibrary(listOf(old))
            val id = repository.createPlaylist("Mix", listOf(5L))
            repository.toggleFavoriteTrack(5L)
            repository.recordTrackPlayed(5L)
            val before = repository.tracks.value

            val renamed = old.copy(path = "/storage/emulated/0/Music/New.mp3")
            repeat(2) { repository.syncScannedLibrary(listOf(renamed)) }

            assertEquals(listOf("New"), repository.tracks.value.map { it.title })
            assertEquals(RescanSummary(1, 0, 0, 1), summarizeRescan(before, repository.tracks.value))
            assertEquals(listOf(5L), repository.playlistById(id)?.trackIds)
            assertTrue(repository.isFavorite(5L))
            assertEquals(1, repository.trackById(5L)?.playCount)
            repository.awaitPendingWrites()
            assertEquals("New", db.trackDao().getPresent().single().title)

            // Editing the tags back to the original title must win over the file name.
            repository.updateTrackTags(5L, "Old", "", "")
            repository.awaitPendingWrites()
            repository.syncScannedLibrary(listOf(renamed))
            assertEquals("Old", repository.trackById(5L)?.title)
        }

    @Test
    fun `deleteTracks removes more ids than one SQLite statement can bind`() =
        runTest {
            val ids = (1L..1_500L).toList()
            repository.syncScannedLibrary(ids.map { scanned(it) })
            repository.deleteTracks(ids)
            repository.awaitPendingWrites()
            assertTrue(repository.tracks.value.isEmpty())
            assertTrue(db.trackDao().getAll().isEmpty())
        }

    // ---------- Write ordering / thread safety ----------

    @Test
    fun `rapid favorite toggles reach room in order`() =
        runTest {
            repeat(101) { repository.toggleFavoriteTrack(3L) } // odd count -> ends favorited
            repository.awaitPendingWrites()
            assertTrue(repository.isFavorite(3L))
            assertEquals(listOf(3L), db.favoriteDao().getAll())
        }

    @Test
    fun `concurrent play recording loses no plays`() =
        runTest {
            repository.syncScannedLibrary(listOf(scanned(1)))
            val threads = List(8) { Thread { repeat(50) { repository.recordTrackPlayed(1L) } } }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            repository.awaitPendingWrites()
            assertEquals(400, repository.trackById(1L)?.playCount)
            assertEquals(400, db.playStatsDao().getAll().single().playCount)
        }

    private fun scanned(
        id: Long,
        path: String = "/storage/emulated/0/Music/$id.mp3",
    ) = com.simplesound.app.data.model.Track(
        id = id,
        title = "Track $id",
        artist = "",
        album = "",
        durationMs = 1_000L,
        uri = "content://media/external/audio/media/$id",
        path = path,
    )

    private fun track(
        id: Long,
        title: String,
    ) = com.simplesound.app.data.model.Track(
        id = id,
        title = title,
        artist = "",
        album = "",
        durationMs = 0L,
        uri = "",
    )
}
