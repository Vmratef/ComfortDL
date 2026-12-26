package com.comfort.app.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Post-download automation rules (#52):
 * - Auto-compress large downloaded videos above a chosen file size threshold (in MB) to a target
 *   resolution (1080p / 720p / 480p), either replacing the original or keeping both.
 * - Auto-convert downloaded still images to a preferred format (JPG / PNG / WebP) globally or
 *   per site (with optional per-site video compression overrides).
 *
 * Stored inside [GalleryDlPreferences.PREFS_NAME] so manual and scheduled Backup & Restore
 * automatically preserve all automation rules.
 */
@Serializable
data class PostDownloadSiteRule(
    val host: String,
    /** Stored [ImageSaveFormat.storedValue] (`""` = Keep original, `"JPG"`, `"PNG"`, `"WEBP"`),
     * or `null` to inherit the global rule. */
    val imageFormat: String? = null,
    /** `true` = always auto-compress for this site, `false` = never auto-compress, `null` = inherit global. */
    val autoCompressEnabled: Boolean? = null,
    /** Optional per-site threshold in MB; `null` inherits global [PostDownloadConfig.autoCompressMinMb]. */
    val autoCompressMinMb: Int? = null,
    /** Optional per-site target height (1080 / 720 / 480); `null` inherits global. */
    val autoCompressTargetHeight: Int? = null,
) {
    fun hasAnyRule(): Boolean =
        imageFormat != null ||
            autoCompressEnabled != null ||
            autoCompressMinMb != null ||
            autoCompressTargetHeight != null
}

@Serializable
data class PostDownloadConfig(
    val autoCompressEnabled: Boolean = false,
    val autoCompressMinMb: Int = 100,
    val autoCompressTargetHeight: Int = 720,
    val autoCompressReplaceOriginal: Boolean = true,
    /** Global still-image conversion format (`""` = Off/Original, `"JPG"`, `"PNG"`, `"WEBP"`). */
    val defaultImageFormat: String = "",
    val siteRules: List<PostDownloadSiteRule> = emptyList(),
) {
    fun activeRuleCount(): Int =
        (if (autoCompressEnabled) 1 else 0) +
            (if (defaultImageFormat.isNotBlank()) 1 else 0) +
            siteRules.count { it.hasAnyRule() }
}

data class ResolvedVideoCompressRule(
    val enabled: Boolean,
    val minBytes: Long,
    val targetHeight: Int,
    val replaceOriginal: Boolean,
) {
    fun matchesSize(fileBytes: Long): Boolean = enabled && fileBytes >= minBytes
}

object PostDownloadRules {
    private const val KEY_POST_RULES = "post_download_rules_json"

    val SIZE_THRESHOLD_MB_CHOICES = listOf(25, 50, 100, 250, 500)
    val TARGET_HEIGHT_CHOICES = listOf(1080, 720, 480)
    val IMAGE_FORMAT_CHOICES = listOf(
        ImageSaveFormat.ORIGINAL,
        ImageSaveFormat.JPG,
        ImageSaveFormat.PNG,
        ImageSaveFormat.WEBP,
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun load(context: Context): PostDownloadConfig {
        val raw = context.applicationContext
            .getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_POST_RULES, null)
        return decode(raw)
    }

    fun save(context: Context, config: PostDownloadConfig) {
        val cleaned = sanitize(config)
        context.applicationContext
            .getSharedPreferences(GalleryDlPreferences.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_POST_RULES, encode(cleaned))
            .apply()
    }

    fun saveSiteRule(context: Context, rule: PostDownloadSiteRule): PostDownloadConfig {
        val host = SiteProfiles.normalizeHost(rule.host) ?: return load(context)
        val current = load(context)
        val cleanedRule = rule.copy(host = host)
        val others = current.siteRules.filterNot { it.host == host }
        val updated = current.copy(
            siteRules = if (cleanedRule.hasAnyRule()) (others + cleanedRule).sortedBy { it.host } else others,
        )
        save(context, updated)
        return load(context)
    }

    fun deleteSiteRule(context: Context, host: String): PostDownloadConfig {
        val normalized = SiteProfiles.normalizeHost(host) ?: host.lowercase()
        val current = load(context)
        val updated = current.copy(siteRules = current.siteRules.filterNot { it.host == normalized })
        save(context, updated)
        return load(context)
    }

    internal fun matchSiteRule(url: String, rules: List<PostDownloadSiteRule>): PostDownloadSiteRule? {
        if (rules.isEmpty()) return null
        val host = SiteProfiles.normalizeHost(url) ?: return null
        val byHost = rules.associateBy { it.host }
        byHost[host]?.let { return it }
        var candidate = host
        while ('.' in candidate) {
            candidate = candidate.substringAfter('.')
            if ('.' !in candidate) break
            byHost[candidate]?.let { return it }
            SiteProfiles.normalizeHost(candidate)?.let { alias ->
                byHost[alias]?.let { return it }
            }
        }
        return null
    }

    /**
     * Resolves the effective still-image save format for a downloaded file.
     * Precedence:
     * 1. Explicit per-download choice from the Configure sheet (if non-ORIGINAL)
     * 2. Per-site post-download automation rule (can explicitly pin `ORIGINAL` to skip global conversion)
     * 3. Global post-download default image format
     * 4. `ORIGINAL` (caller still applies legacy `webpToJpg` toggle when `explicitOrSiteKeepOriginal` is false)
     */
    fun resolveImageFormat(
        url: String,
        explicitDownloadFormat: ImageSaveFormat,
        config: PostDownloadConfig,
    ): ImageSaveFormat {
        if (explicitDownloadFormat != ImageSaveFormat.ORIGINAL) return explicitDownloadFormat
        val siteRule = matchSiteRule(url, config.siteRules)
        if (siteRule?.imageFormat != null) {
            return ImageSaveFormat.fromStored(siteRule.imageFormat)
        }
        if (config.defaultImageFormat.isNotBlank()) {
            return ImageSaveFormat.fromStored(config.defaultImageFormat)
        }
        return ImageSaveFormat.ORIGINAL
    }

    /** True if a per-site rule explicitly chose "Keep original" so legacy WebP->JPG is also skipped. */
    fun siteExplicitlyKeepsOriginalImage(url: String, config: PostDownloadConfig): Boolean =
        matchSiteRule(url, config.siteRules)?.imageFormat == ""

    fun resolveVideoCompress(url: String, config: PostDownloadConfig): ResolvedVideoCompressRule {
        val siteRule = matchSiteRule(url, config.siteRules)
        val enabled = siteRule?.autoCompressEnabled ?: config.autoCompressEnabled
        val minMb = (siteRule?.autoCompressMinMb ?: config.autoCompressMinMb)
            .takeIf { it in SIZE_THRESHOLD_MB_CHOICES } ?: 100
        val targetHeight = (siteRule?.autoCompressTargetHeight ?: config.autoCompressTargetHeight)
            .takeIf { it in TARGET_HEIGHT_CHOICES } ?: 720
        return ResolvedVideoCompressRule(
            enabled = enabled,
            minBytes = minMb.toLong() * 1024L * 1024L,
            targetHeight = targetHeight,
            replaceOriginal = config.autoCompressReplaceOriginal,
        )
    }

    internal fun sanitize(config: PostDownloadConfig): PostDownloadConfig {
        val safeMb = if (config.autoCompressMinMb in SIZE_THRESHOLD_MB_CHOICES) config.autoCompressMinMb else 100
        val safeHeight = if (config.autoCompressTargetHeight in TARGET_HEIGHT_CHOICES) config.autoCompressTargetHeight else 720
        val safeImg = ImageSaveFormat.fromStored(config.defaultImageFormat)
            .takeIf { it in IMAGE_FORMAT_CHOICES }?.storedValue.orEmpty()
        val safeSites = config.siteRules.mapNotNull { r ->
            val host = SiteProfiles.normalizeHost(r.host) ?: return@mapNotNull null
            val cleaned = r.copy(
                host = host,
                imageFormat = r.imageFormat?.let { stored ->
                    if (stored.isEmpty()) ""
                    else ImageSaveFormat.fromStored(stored).takeIf { it in IMAGE_FORMAT_CHOICES }?.storedValue.orEmpty()
                },
                autoCompressMinMb = r.autoCompressMinMb?.takeIf { it in SIZE_THRESHOLD_MB_CHOICES },
                autoCompressTargetHeight = r.autoCompressTargetHeight?.takeIf { it in TARGET_HEIGHT_CHOICES },
            )
            cleaned.takeIf { it.hasAnyRule() }
        }.distinctBy { it.host }.sortedBy { it.host }
        return config.copy(
            autoCompressMinMb = safeMb,
            autoCompressTargetHeight = safeHeight,
            defaultImageFormat = safeImg,
            siteRules = safeSites,
        )
    }

    internal fun encode(config: PostDownloadConfig): String = json.encodeToString(sanitize(config))

    internal fun decode(raw: String?): PostDownloadConfig {
        if (raw.isNullOrBlank()) return PostDownloadConfig()
        return runCatching { sanitize(json.decodeFromString<PostDownloadConfig>(raw)) }
            .getOrDefault(PostDownloadConfig())
    }
}
