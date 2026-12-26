package com.comfort.app.data

import android.content.Context
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Preferences and helpers for Settings › Backup & restore › Automatic backups (#50).
 * Stored in its own SharedPreferences file (`auto_backup_prefs`) so restoring a manual backup on
 * another device never imports a dead SAF tree URI from the old phone.
 */
object AutoBackupSettings {
    private const val PREFS = "auto_backup_prefs"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_FOLDER_URI = "folder_uri"
    private const val KEY_INTERVAL_DAYS = "interval_days"
    private const val KEY_KEEP_COUNT = "keep_count"
    private const val KEY_INCLUDE_SETTINGS = "include_settings"
    private const val KEY_INCLUDE_HISTORY = "include_history"
    private const val KEY_INCLUDE_SUBSCRIPTIONS = "include_subscriptions"
    private const val KEY_INCLUDE_COOKIES = "include_cookies"
    private const val KEY_LAST_RUN_MS = "last_run_ms"
    private const val KEY_LAST_STATUS = "last_status"
    private const val KEY_LAST_OK = "last_ok"

    const val AUTO_BACKUP_PREFIX = "comfort-auto-backup-"
    const val AUTO_BACKUP_SUFFIX = ".json"

    val INTERVAL_CHOICES = listOf(1, 7, 14, 30)
    val KEEP_CHOICES = listOf(3, 5, 10, 0) // 0 = unlimited

    data class Config(
        val enabled: Boolean,
        val folderUri: String?,
        val intervalDays: Int,
        val keepCount: Int,
        val includeSettings: Boolean,
        val includeHistory: Boolean,
        val includeSubscriptions: Boolean,
        val includeCookies: Boolean,
        val lastRunMs: Long,
        val lastStatus: String?,
        val lastOk: Boolean,
    ) {
        val parts: BackupRestore.Parts
            get() = BackupRestore.Parts(
                settings = includeSettings,
                cookies = includeCookies,
                history = includeHistory,
                subscriptions = includeSubscriptions,
            )

        val hasAnyPart: Boolean
            get() = includeSettings || includeHistory || includeSubscriptions || includeCookies
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): Config {
        val p = prefs(context)
        return Config(
            enabled = p.getBoolean(KEY_ENABLED, false),
            folderUri = p.getString(KEY_FOLDER_URI, null)?.takeIf { it.isNotBlank() },
            intervalDays = p.getInt(KEY_INTERVAL_DAYS, 7).let { if (it in INTERVAL_CHOICES) it else 7 },
            keepCount = p.getInt(KEY_KEEP_COUNT, 5).let { if (it in KEEP_CHOICES) it else 5 },
            includeSettings = p.getBoolean(KEY_INCLUDE_SETTINGS, true),
            includeHistory = p.getBoolean(KEY_INCLUDE_HISTORY, true),
            includeSubscriptions = p.getBoolean(KEY_INCLUDE_SUBSCRIPTIONS, true),
            includeCookies = p.getBoolean(KEY_INCLUDE_COOKIES, false),
            lastRunMs = p.getLong(KEY_LAST_RUN_MS, 0L),
            lastStatus = p.getString(KEY_LAST_STATUS, null)?.takeIf { it.isNotBlank() },
            lastOk = p.getBoolean(KEY_LAST_OK, true),
        )
    }

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }

    fun setFolderUri(context: Context, uri: String?) {
        prefs(context).edit().putString(KEY_FOLDER_URI, uri).apply()
    }

    fun setIntervalDays(context: Context, days: Int) {
        val safe = if (days in INTERVAL_CHOICES) days else 7
        prefs(context).edit().putInt(KEY_INTERVAL_DAYS, safe).apply()
    }

    fun setKeepCount(context: Context, keep: Int) {
        val safe = if (keep in KEEP_CHOICES) keep else 5
        prefs(context).edit().putInt(KEY_KEEP_COUNT, safe).apply()
    }

    fun setParts(
        context: Context,
        settings: Boolean,
        history: Boolean,
        subscriptions: Boolean,
        cookies: Boolean,
    ) {
        prefs(context).edit()
            .putBoolean(KEY_INCLUDE_SETTINGS, settings)
            .putBoolean(KEY_INCLUDE_HISTORY, history)
            .putBoolean(KEY_INCLUDE_SUBSCRIPTIONS, subscriptions)
            .putBoolean(KEY_INCLUDE_COOKIES, cookies)
            .apply()
    }

    fun recordRun(context: Context, nowMs: Long, ok: Boolean, status: String) {
        prefs(context).edit()
            .putLong(KEY_LAST_RUN_MS, nowMs)
            .putBoolean(KEY_LAST_OK, ok)
            .putString(KEY_LAST_STATUS, status)
            .apply()
    }

    /** Generates a timestamped filename strictly prefixed with [AUTO_BACKUP_PREFIX]. */
    fun autoBackupFilename(nowMs: Long): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd-HHmm", Locale.US).format(Date(nowMs))
        return "$AUTO_BACKUP_PREFIX$stamp$AUTO_BACKUP_SUFFIX"
    }

    /** Returns whether [name] is a Comfort automatic backup file eligible for retention pruning. */
    fun isAutoBackupFilename(name: String?): Boolean =
        name != null && name.startsWith(AUTO_BACKUP_PREFIX) && name.endsWith(AUTO_BACKUP_SUFFIX)

    /** Given `(filename, lastModifiedMs)` entries in the target folder, returns the oldest
     * automatic backup filenames to delete so at most [keepCount] remain (0 = keep all). */
    fun selectFilesToPrune(files: List<Pair<String, Long>>, keepCount: Int): List<String> {
        if (keepCount <= 0) return emptyList()
        val autoBackups = files
            .filter { (name, _) -> isAutoBackupFilename(name) }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenByDescending { it.first })
        if (autoBackups.size <= keepCount) return emptyList()
        return autoBackups.drop(keepCount).map { it.first }
    }

    /** Turns a SAF tree URI like `content://.../tree/primary%3ADocuments%2FComfort` into
     * a human-readable folder path (`Documents/Comfort`). */
    fun friendlyFolderName(uriString: String?): String? {
        if (uriString.isNullOrBlank()) return null
        val decoded = runCatching {
            URLDecoder.decode(uriString.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(uriString)
        val afterTree = decoded.substringAfter("/tree/", decoded)
        val cleaned = afterTree.substringAfter(':', afterTree).trim('/')
        return cleaned.ifBlank { decoded }
    }
}
