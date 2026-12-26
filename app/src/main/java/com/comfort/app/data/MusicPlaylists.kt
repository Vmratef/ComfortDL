package com.comfort.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * Custom Music Player playlists (#51). Stores ordered lists of audio download / song IDs inside
 * [GalleryDlPreferences.PREFS_NAME] so manual and scheduled Backup & Restore include playlists
 * automatically.
 */
@Serializable
data class MusicPlaylist(
    val id: String,
    val name: String,
    val songIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
)

object MusicPlaylists {
    private const val KEY_PLAYLISTS = "music_playlists_json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val _playlists = MutableStateFlow<List<MusicPlaylist>>(emptyList())
    val playlists: StateFlow<List<MusicPlaylist>> = _playlists.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(context: Context): List<MusicPlaylist> {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val raw = prefs(context).getString(KEY_PLAYLISTS, null)
                    _playlists.value = decode(raw)
                    loaded = true
                }
            }
        }
        return _playlists.value
    }

    fun reload(context: Context) {
        synchronized(this) {
            val raw = prefs(context).getString(KEY_PLAYLISTS, null)
            _playlists.value = decode(raw)
            loaded = true
        }
    }

    fun create(
        context: Context,
        name: String,
        initialSongIds: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): MusicPlaylist? {
        val clean = normalizeName(name) ?: return null
        val current = ensureLoaded(context)
        val created = MusicPlaylist(
            id = UUID.randomUUID().toString(),
            name = clean,
            songIds = initialSongIds.filter { it.isNotBlank() }.distinct(),
            createdAt = nowMs,
        )
        persist(context, current + created)
        return created
    }

    fun rename(context: Context, playlistId: String, newName: String): Boolean {
        val clean = normalizeName(newName) ?: return false
        val current = ensureLoaded(context)
        if (current.none { it.id == playlistId }) return false
        persist(context, current.map { if (it.id == playlistId) it.copy(name = clean) else it })
        return true
    }

    fun delete(context: Context, playlistId: String) {
        val current = ensureLoaded(context)
        val updated = current.filterNot { it.id == playlistId }
        if (updated.size != current.size) persist(context, updated)
    }

    fun addSongs(context: Context, playlistId: String, songIds: Collection<String>) {
        if (songIds.isEmpty()) return
        val current = ensureLoaded(context)
        val updated = addSongsToList(current, playlistId, songIds)
        if (updated !== current) persist(context, updated)
    }

    fun removeSong(context: Context, playlistId: String, songId: String) {
        val current = ensureLoaded(context)
        val updated = removeSongFromList(current, playlistId, songId)
        if (updated !== current) persist(context, updated)
    }

    fun moveSong(context: Context, playlistId: String, fromIndex: Int, toIndex: Int) {
        val current = ensureLoaded(context)
        val updated = moveSongInList(current, playlistId, fromIndex, toIndex)
        if (updated !== current) persist(context, updated)
    }

    fun setSongPlaylists(context: Context, songId: String, selectedPlaylistIds: Set<String>) {
        if (songId.isBlank()) return
        val current = ensureLoaded(context)
        persist(context, applySongPlaylists(current, songId, selectedPlaylistIds))
    }

    /** Resolves a playlist's [songIds] against available audio [downloads] in playlist order.
     * Supports both direct download IDs and multi-track song IDs (`<downloadId>#<pos>`). */
    fun resolveDownloadEntities(
        playlist: MusicPlaylist,
        downloads: List<DownloadEntity>,
    ): List<DownloadEntity> {
        val byId = downloads
            .filter { it.isAudio && it.status != DownloadStatus.DELETED }
            .associateBy { it.id }
        val seen = HashSet<String>()
        return playlist.songIds.mapNotNull { rawId ->
            val downloadId = rawId.substringBefore('#')
            if (!seen.add(downloadId)) return@mapNotNull null
            byId[downloadId]
        }
    }

    internal fun normalizeName(raw: String): String? =
        raw.trim().replace(Regex("\\s+"), " ").take(60).ifBlank { null }

    internal fun addSongsToList(
        list: List<MusicPlaylist>,
        playlistId: String,
        songIds: Collection<String>,
    ): List<MusicPlaylist> {
        val toAdd = songIds.filter { it.isNotBlank() }
        if (toAdd.isEmpty()) return list
        var changed = false
        val updated = list.map { p ->
            if (p.id != playlistId) p
            else {
                val merged = (p.songIds + toAdd).distinct()
                if (merged.size == p.songIds.size) p
                else {
                    changed = true
                    p.copy(songIds = merged)
                }
            }
        }
        return if (changed) updated else list
    }

    internal fun removeSongFromList(
        list: List<MusicPlaylist>,
        playlistId: String,
        songId: String,
    ): List<MusicPlaylist> {
        var changed = false
        val updated = list.map { p ->
            if (p.id != playlistId) p
            else {
                val filtered = p.songIds.filterNot { it == songId || it.substringBefore('#') == songId }
                if (filtered.size == p.songIds.size) p
                else {
                    changed = true
                    p.copy(songIds = filtered)
                }
            }
        }
        return if (changed) updated else list
    }

    internal fun moveSongInList(
        list: List<MusicPlaylist>,
        playlistId: String,
        fromIndex: Int,
        toIndex: Int,
    ): List<MusicPlaylist> {
        var changed = false
        val updated = list.map { p ->
            if (p.id != playlistId) p
            else if (fromIndex == toIndex || fromIndex !in p.songIds.indices || toIndex !in p.songIds.indices) p
            else {
                changed = true
                val copy = p.songIds.toMutableList()
                copy.add(toIndex, copy.removeAt(fromIndex))
                p.copy(songIds = copy)
            }
        }
        return if (changed) updated else list
    }

    internal fun applySongPlaylists(
        list: List<MusicPlaylist>,
        songId: String,
        selectedPlaylistIds: Set<String>,
    ): List<MusicPlaylist> = list.map { p ->
        val want = p.id in selectedPlaylistIds
        val has = p.songIds.any { it == songId || it.substringBefore('#') == songId }
        when {
            want && !has -> p.copy(songIds = p.songIds + songId)
            !want && has -> p.copy(songIds = p.songIds.filterNot { it == songId || it.substringBefore('#') == songId })
            else -> p
        }
    }

    internal fun encode(list: List<MusicPlaylist>): String = json.encodeToString(list)

    internal fun decode(raw: String?): List<MusicPlaylist> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<MusicPlaylist>>(raw)
                .mapNotNull { p ->
                    val name = normalizeName(p.name) ?: return@mapNotNull null
                    if (p.id.isBlank()) return@mapNotNull null
                    p.copy(name = name, songIds = p.songIds.filter { it.isNotBlank() }.distinct())
                }
                .distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    private fun persist(context: Context, list: List<MusicPlaylist>) {
        _playlists.value = list
        loaded = true
        prefs(context).edit().putString(KEY_PLAYLISTS, encode(list)).apply()
    }
}
