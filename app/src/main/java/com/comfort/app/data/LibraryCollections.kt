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
 * Custom Library collections / tags (#51) for organizing videos, photos, comics, and audio beyond
 * Favorites and Private. Stored as JSON inside [GalleryDlPreferences.PREFS_NAME] so manual and
 * scheduled Backup & Restore automatically include collections.
 */
@Serializable
data class LibraryCollection(
    val id: String,
    val name: String,
    val itemIds: List<String> = emptyList(),
    val createdAt: Long = 0L,
)

object LibraryCollections {
    private const val KEY_COLLECTIONS = "library_collections_json"
    private const val KEY_HOW_TO_USE_SEEN = "collections_how_to_use_seen"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val _collections = MutableStateFlow<List<LibraryCollection>>(emptyList())
    val collections: StateFlow<List<LibraryCollection>> = _collections.asStateFlow()

    @Volatile
    private var loaded = false

    fun hasSeenHowToUse(context: Context): Boolean =
        prefs(context).getBoolean(KEY_HOW_TO_USE_SEEN, false)

    fun markHowToUseSeen(context: Context) {
        prefs(context).edit().putBoolean(KEY_HOW_TO_USE_SEEN, true).apply()
    }

    fun ensureLoaded(context: Context): List<LibraryCollection> {
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    val raw = prefs(context).getString(KEY_COLLECTIONS, null)
                    _collections.value = decode(raw)
                    loaded = true
                }
            }
        }
        return _collections.value
    }

    fun reload(context: Context) {
        synchronized(this) {
            val raw = prefs(context).getString(KEY_COLLECTIONS, null)
            _collections.value = decode(raw)
            loaded = true
        }
    }

    fun create(
        context: Context,
        name: String,
        initialItemIds: Collection<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): LibraryCollection? {
        val clean = normalizeName(name) ?: return null
        val current = ensureLoaded(context)
        val created = LibraryCollection(
            id = UUID.randomUUID().toString(),
            name = clean,
            itemIds = initialItemIds.filter { it.isNotBlank() }.distinct(),
            createdAt = nowMs,
        )
        persist(context, current + created)
        return created
    }

    fun rename(context: Context, collectionId: String, newName: String): Boolean {
        val clean = normalizeName(newName) ?: return false
        val current = ensureLoaded(context)
        if (current.none { it.id == collectionId }) return false
        persist(context, current.map { if (it.id == collectionId) it.copy(name = clean) else it })
        return true
    }

    fun delete(context: Context, collectionId: String) {
        val current = ensureLoaded(context)
        val updated = current.filterNot { it.id == collectionId }
        if (updated.size != current.size) persist(context, updated)
    }

    fun addItems(context: Context, collectionId: String, downloadIds: Collection<String>) {
        if (downloadIds.isEmpty()) return
        val current = ensureLoaded(context)
        val updated = addItemsToList(current, collectionId, downloadIds)
        if (updated !== current) persist(context, updated)
    }

    fun removeItems(context: Context, collectionId: String, downloadIds: Collection<String>) {
        if (downloadIds.isEmpty()) return
        val current = ensureLoaded(context)
        val updated = removeItemsFromList(current, collectionId, downloadIds)
        if (updated !== current) persist(context, updated)
    }

    fun setItemCollections(context: Context, downloadId: String, selectedCollectionIds: Set<String>) {
        if (downloadId.isBlank()) return
        val current = ensureLoaded(context)
        val updated = applyItemCollections(current, downloadId, selectedCollectionIds)
        persist(context, updated)
    }

    fun collectionsContaining(downloadId: String, list: List<LibraryCollection> = _collections.value): Set<String> =
        list.filterTo(HashSet()) { downloadId in it.itemIds }.mapTo(HashSet()) { it.id }

    internal fun normalizeName(raw: String): String? =
        raw.trim().replace(Regex("\\s+"), " ").take(60).ifBlank { null }

    internal fun addItemsToList(
        list: List<LibraryCollection>,
        collectionId: String,
        downloadIds: Collection<String>,
    ): List<LibraryCollection> {
        val toAdd = downloadIds.filter { it.isNotBlank() }
        if (toAdd.isEmpty()) return list
        var changed = false
        val updated = list.map { c ->
            if (c.id != collectionId) c
            else {
                val merged = (c.itemIds + toAdd).distinct()
                if (merged.size == c.itemIds.size) c
                else {
                    changed = true
                    c.copy(itemIds = merged)
                }
            }
        }
        return if (changed) updated else list
    }

    internal fun removeItemsFromList(
        list: List<LibraryCollection>,
        collectionId: String,
        downloadIds: Collection<String>,
    ): List<LibraryCollection> {
        val drop = downloadIds.toHashSet()
        if (drop.isEmpty()) return list
        var changed = false
        val updated = list.map { c ->
            if (c.id != collectionId) c
            else {
                val filtered = c.itemIds.filterNot { it in drop }
                if (filtered.size == c.itemIds.size) c
                else {
                    changed = true
                    c.copy(itemIds = filtered)
                }
            }
        }
        return if (changed) updated else list
    }

    internal fun applyItemCollections(
        list: List<LibraryCollection>,
        downloadId: String,
        selectedCollectionIds: Set<String>,
    ): List<LibraryCollection> = list.map { c ->
        val want = c.id in selectedCollectionIds
        val has = downloadId in c.itemIds
        when {
            want && !has -> c.copy(itemIds = c.itemIds + downloadId)
            !want && has -> c.copy(itemIds = c.itemIds.filterNot { it == downloadId })
            else -> c
        }
    }

    internal fun encode(list: List<LibraryCollection>): String = json.encodeToString(list)

    internal fun decode(raw: String?): List<LibraryCollection> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<LibraryCollection>>(raw)
                .mapNotNull { c ->
                    val name = normalizeName(c.name) ?: return@mapNotNull null
                    if (c.id.isBlank()) return@mapNotNull null
                    c.copy(name = name, itemIds = c.itemIds.filter { it.isNotBlank() }.distinct())
                }
                .distinctBy { it.id }
        }.getOrDefault(emptyList())
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)

    private fun persist(context: Context, list: List<LibraryCollection>) {
        _collections.value = list
        loaded = true
        prefs(context).edit().putString(KEY_COLLECTIONS, encode(list)).apply()
    }
}
