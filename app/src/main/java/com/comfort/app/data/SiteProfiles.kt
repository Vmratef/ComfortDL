package com.comfort.app.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

/**
 * Per-site download defaults (Settings › Downloads › Per-site download rules).
 *
 * Every field is nullable: `null` means "use the global default". Stored as JSON inside
 * [GalleryDlPreferences.PREFS_NAME] so Backup & Restore automatically includes all site rules.
 */
@Serializable
data class SiteProfile(
    val host: String,
    val videoQuality: String? = null,
    val outputFormat: String? = null,
    val audioFormat: String? = null,
    val imageSaveFormat: String? = null,
    val isPrivate: Boolean? = null,
    val filenameTemplate: String? = null,
    val sponsorBlockMode: String? = null,
) {
    fun hasAnyOverride(): Boolean =
        videoQuality != null ||
            outputFormat != null ||
            audioFormat != null ||
            imageSaveFormat != null ||
            isPrivate != null ||
            !filenameTemplate.isNullOrBlank() ||
            sponsorBlockMode != null

    fun resolvedVideoQuality(): VideoQuality? =
        videoQuality?.let { runCatching { VideoQuality.valueOf(it) }.getOrNull() }

    fun resolvedOutputFormat(): OutputFormat? =
        outputFormat?.let { runCatching { OutputFormat.valueOf(it) }.getOrNull() }

    fun resolvedAudioFormat(): AudioFormat? =
        audioFormat?.let { runCatching { AudioFormat.valueOf(it) }.getOrNull() }

    fun resolvedImageSaveFormat(): ImageSaveFormat? =
        imageSaveFormat?.let { ImageSaveFormat.fromStored(it) }?.takeIf { it != ImageSaveFormat.ORIGINAL }
}

object SiteProfiles {
    private const val KEY_SITE_PROFILES = "site_profiles_json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    /** Short-link / mirror aliases mapped to their canonical site host. */
    private val HOST_ALIASES = mapOf(
        "youtu.be" to "youtube.com",
        "twitter.com" to "x.com",
        "vxtwitter.com" to "x.com",
        "fxtwitter.com" to "x.com",
        "fixupx.com" to "x.com",
        "instagr.am" to "instagram.com",
        "redd.it" to "reddit.com",
        "old.reddit.com" to "reddit.com",
        "vm.tiktok.com" to "tiktok.com",
        "vt.tiktok.com" to "tiktok.com",
    )

    /** Normalizes a user-typed domain or full URL into a lowercase host without `www.`/`m.`/`mobile.`. */
    fun normalizeHost(input: String): String? {
        val trimmed = input.trim()
        if (trimmed.isBlank()) return null
        val withScheme = if ("://" in trimmed) trimmed else "https://$trimmed"
        val rawHost = runCatching { URI(withScheme).host }.getOrNull()
            ?: trimmed.substringBefore('/').substringBefore('?').substringBefore('#')
        val clean = rawHost.lowercase()
            .removePrefix("www.")
            .removePrefix("m.")
            .removePrefix("mobile.")
            .trim('.')
        if (clean.isBlank() || '.' !in clean || clean.any { it.isWhitespace() }) return null
        return HOST_ALIASES[clean] ?: clean
    }

    /** Matches [url] against [profiles]: exact host first (e.g. `music.youtube.com`), then
     * parent domain (e.g. `youtube.com`). */
    internal fun matchUrl(url: String, profiles: List<SiteProfile>): SiteProfile? {
        if (profiles.isEmpty()) return null
        val host = normalizeHost(url) ?: return null
        val byHost = profiles.associateBy { it.host }
        byHost[host]?.let { return it }
        var candidate = host
        while ('.' in candidate) {
            candidate = candidate.substringAfter('.')
            if ('.' !in candidate) break
            byHost[candidate]?.let { return it }
        }
        return null
    }

    internal fun decode(raw: String?): List<SiteProfile> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            json.decodeFromString<List<SiteProfile>>(raw)
                .mapNotNull { p ->
                    val h = normalizeHost(p.host) ?: return@mapNotNull null
                    p.copy(host = h, filenameTemplate = p.filenameTemplate?.trim()?.ifBlank { null })
                }
                .filter { it.hasAnyOverride() }
                .distinctBy { it.host }
                .sortedBy { it.host }
        }.getOrDefault(emptyList())
    }

    internal fun encode(profiles: List<SiteProfile>): String =
        json.encodeToString(profiles.filter { it.hasAnyOverride() }.sortedBy { it.host })

    fun all(context: Context): List<SiteProfile> {
        val raw = context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_SITE_PROFILES, null)
        return decode(raw)
    }

    fun forUrl(context: Context, url: String): SiteProfile? = matchUrl(url, all(context))

    fun save(context: Context, profile: SiteProfile) {
        val host = normalizeHost(profile.host) ?: return
        val cleaned = profile.copy(
            host = host,
            filenameTemplate = profile.filenameTemplate?.trim()?.ifBlank { null },
        )
        val updated = all(context).filterNot { it.host == host }.toMutableList()
        if (cleaned.hasAnyOverride()) updated += cleaned
        persist(context, updated)
    }

    fun delete(context: Context, host: String) {
        val normalized = normalizeHost(host) ?: host.lowercase()
        val updated = all(context).filterNot { it.host == normalized }
        persist(context, updated)
    }

    private fun persist(context: Context, profiles: List<SiteProfile>) {
        context.getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SITE_PROFILES, encode(profiles))
            .apply()
    }
}
