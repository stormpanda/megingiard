package com.stormpanda.megingiard.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import com.stormpanda.megingiard.AppLog
import com.stormpanda.megingiard.catalog.DisplayDetector
import com.stormpanda.megingiard.config.ConfigManager
import com.stormpanda.megingiard.config.InternalBackup
import com.stormpanda.megingiard.input.TouchInjector
import com.stormpanda.megingiard.macropad.LayoutCanvasSpec
import com.stormpanda.megingiard.macropad.MacroPadState
import com.stormpanda.megingiard.update.UpdateManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import java.io.File
import java.time.LocalDate

private val backupsJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

private const val SETTINGS_DATASTORE_NAME = "megingiard_settings"
private const val INTERNAL_BACKUPS_DIR = "backups"
private const val INTERNAL_BACKUPS_FILENAME = "internal_backups.json"
private const val INTERNAL_BACKUPS_TMP_SUFFIX = ".tmp"
private const val MAX_INTERNAL_BACKUPS = 5

/** Per-app language preference. [SYSTEM] follows the device locale. */
enum class AppLanguage { SYSTEM, EN, DE, RU, ZH_TW }

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = SETTINGS_DATASTORE_NAME,
    corruptionHandler =
        ReplaceFileCorruptionHandler {
            emptyPreferences()
        },
)

private const val DEFAULT_ACCENT_COLOR: Int = (0xFFCC0000).toInt()

private const val TAG = "SettingsManager"

// Max wait for DataStore on the main thread during the synchronous bootstrap in init().
// If DataStore does not respond within this window, the default log level (WARN) is kept
// and startup continues normally — preventing an ANR on slow/unavailable storage.
private const val DATASTORE_BOOTSTRAP_TIMEOUT_MS = 500L

object SettingsManager {
    // Preference keys + section maps live in SettingsKeys.kt (same package, internal).

    // App-lifetime scope: intentionally never cancelled — this singleton lives for the
    // duration of the process. Cancellation is handled by process termination.
    internal var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var dataStore: DataStore<Preferences>
    private var appFilesDir: File? = null
    private var initialized = false
    private val settingsLoadLock = Any()
    private val backupsLock = Any()
    private val backupsPersistLock = Any()

    @Volatile
    private var isSettingsLoaded = false

    @Volatile
    private var isInternalBackupsLoaded = false

    private val _internalBackups = MutableStateFlow<List<InternalBackup>>(emptyList())
    val internalBackups: StateFlow<List<InternalBackup>> = _internalBackups.asStateFlow()

    private val _excludeFromRecents = MutableStateFlow(false)
    val excludeFromRecents: StateFlow<Boolean> = _excludeFromRecents.asStateFlow()

    private val _accentColor = MutableStateFlow(DEFAULT_ACCENT_COLOR)
    val accentColor: StateFlow<Int> = _accentColor.asStateFlow()

    private val _customAccentColor = MutableStateFlow(DEFAULT_ACCENT_COLOR)
    val customAccentColor: StateFlow<Int> = _customAccentColor.asStateFlow()

    private val _themeMode = MutableStateFlow(ThemeMode.DARK)
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _overlayAtBottom = MutableStateFlow(false)
    val overlayAtBottom: StateFlow<Boolean> = _overlayAtBottom.asStateFlow()

    private val _overlayFadeOut = MutableStateFlow(false)
    val overlayFadeOut: StateFlow<Boolean> = _overlayFadeOut.asStateFlow()

    private val _steamGridDbApiToken = MutableStateFlow("")
    val steamGridDbApiToken: StateFlow<String> = _steamGridDbApiToken.asStateFlow()

    private val _defaultExportAuthor = MutableStateFlow("")
    val defaultExportAuthor: StateFlow<String> = _defaultExportAuthor.asStateFlow()

    const val CURRENT_WELCOME_TOUR_VERSION = 1

    private val _welcomeTourCompletedVersion = MutableStateFlow(0)
    val welcomeTourCompletedVersion: StateFlow<Int> = _welcomeTourCompletedVersion.asStateFlow()

    // Mirror settings live in [MirrorSettings] (pinch-while-projecting + remember-* flags + session save/restore).
    // Keyboard settings live in [KeyboardSettings].
    // Touchpad settings live in [TouchpadSettings].
    // MacroPad recording dialogs + gamepad-swap + macropad profile data live in [MacroPadSettings].

    // App language
    private val _appLanguage = MutableStateFlow(AppLanguage.SYSTEM)
    val appLanguage: StateFlow<AppLanguage> = _appLanguage.asStateFlow()

    // Logging
    val logLevel: StateFlow<AppLog.Level> = AppLog.levelFlow

    fun resetForTesting(
        context: Context? = null,
        testScope: CoroutineScope? = null,
    ) {
        scope.cancel()
        scope = testScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
        initialized = false
        _themeMode.value = ThemeMode.DARK
        _accentColor.value = DEFAULT_ACCENT_COLOR
        _customAccentColor.value = DEFAULT_ACCENT_COLOR
        _overlayAtBottom.value = false
        _overlayFadeOut.value = false
        _excludeFromRecents.value = false
        _steamGridDbApiToken.value = ""
        _defaultExportAuthor.value = ""
        _appLanguage.value = AppLanguage.SYSTEM
        AppLog.level = AppLog.Level.WARN
        _welcomeTourCompletedVersion.value = 0
        _internalBackups.value = emptyList()
        isSettingsLoaded = false
        isInternalBackupsLoaded = false
        val dirsToClean = listOfNotNull(appFilesDir, context?.applicationContext?.filesDir).distinct()
        for (dir in dirsToClean) {
            runCatching {
                internalBackupsFile(dir).delete()
                File(dir, "$INTERNAL_BACKUPS_DIR/$INTERNAL_BACKUPS_FILENAME$INTERNAL_BACKUPS_TMP_SUFFIX").delete()
            }
        }
        appFilesDir = null
        TouchpadSettings.resetForTesting()
        MirrorSettings.resetForTesting()
        MacroPadState.resetForTesting()
        MacroPadSettings.resetForTesting()
        KeyboardSettings.resetForTesting()
        UpdateManager.resetForTesting()
        if (::dataStore.isInitialized) {
            runBlocking {
                try {
                    dataStore.edit { it.clear() }
                    dataStore.data.first()
                } catch (_: Exception) {
                }
            }
        }
        if (context != null) {
            init(context)
        }
    }

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val appContext = context.applicationContext
        appFilesDir = appContext.filesDir
        dataStore = appContext.settingsDataStore

        DisplayDetector.resolveSecondaryDisplaySize(appContext)?.let { size ->
            if (size.widthPx > 0 && size.heightPx > 0) {
                MacroPadState.setHostSecondaryCanvas(LayoutCanvasSpec(size.widthPx, size.heightPx))
            }
        }
        TouchInjector.updatePrimaryDisplayRotation(DisplayDetector.resolvePrimaryDisplayRotation(appContext))

        // Hand the shared DataStore + scope to feature-scoped sub-managers before reading
        // bootstrap preferences so all sub-managers are ready for load-once hydration.
        KeyboardSettings.init(dataStore, scope)
        TouchpadSettings.init(dataStore, scope)
        MirrorSettings.init(dataStore, scope)
        MacroPadSettings.init(dataStore, scope)
        UpdateManager.init(dataStore, scope)

        // Apply bootstrap settings (log level, theme, accent, SteamGridDB token,
        // and MacroPad profiles) synchronously before returning so that code
        // running immediately after init() (e.g. SignatureGuard, initial UI frame)
        // already uses the user-configured state. A bounded timeout prevents ANR on
        // pathological I/O — if DataStore does not respond within the window,
        // defaults are retained and async load-once hydration finishes in the background.
        var bootstrapPrefs: Preferences? = null
        runBlocking(Dispatchers.IO) {
            try {
                val prefs =
                    withTimeoutOrNull(DATASTORE_BOOTSTRAP_TIMEOUT_MS) {
                        dataStore.data.first()
                    }
                if (prefs != null) {
                    bootstrapPrefs = prefs
                    ensureSettingsLoadedOnce(prefs)
                } else {
                    AppLog.w(TAG, "DataStore bootstrap timed out — retaining default log level")
                }
            } catch (e: Exception) {
                AppLog.w(
                    TAG,
                    "DataStore bootstrap failed (${e.javaClass.simpleName}): ${e.message ?: "no message"} - retaining default log level",
                )
            }
        }

        scope.launch {
            val prefs =
                bootstrapPrefs
                    ?: dataStore.data
                        .catch { emit(emptyPreferences()) }
                        .first()
            ensureSettingsLoadedOnce(prefs)
            ensureInternalBackupsLoaded(appContext, prefs)
            triggerAutoBackupIfNeeded(appContext)
        }
    }

    private fun ensureSettingsLoadedOnce(prefs: Preferences) {
        synchronized(settingsLoadLock) {
            if (isSettingsLoaded) return
            isSettingsLoaded = true
            AppLog.i(TAG, "settings loaded once from DataStore")
            applyLoadedPrefs(prefs)
        }
    }

    private fun applyLoadedPrefs(prefs: Preferences) {
        applyBootstrapPrefs(prefs)
        prefs[KEY_EXCLUDE_FROM_RECENTS]?.let { _excludeFromRecents.value = it }
        prefs[KEY_OVERLAY_AT_BOTTOM]?.let { _overlayAtBottom.value = it }
        prefs[KEY_OVERLAY_FADE_OUT]?.let { _overlayFadeOut.value = it }

        MirrorSettings.loadFrom(prefs)
        KeyboardSettings.loadFrom(prefs)
        TouchpadSettings.loadFrom(prefs)
        prefs[KEY_APP_LANGUAGE]?.let { name -> AppLanguage.entries.firstOrNull { it.name == name } }?.let {
            _appLanguage.value = it
        }
        UpdateManager.loadFrom(prefs)
    }

    private fun applyBootstrapPrefs(prefs: Preferences) {
        prefs[KEY_LOG_LEVEL]?.let { name -> AppLog.Level.entries.firstOrNull { it.name == name } }?.let {
            AppLog.level = it
        }
        prefs[KEY_THEME_MODE]?.let { name -> ThemeMode.entries.firstOrNull { it.name == name } }?.let {
            _themeMode.value = it
        }
        prefs[KEY_ACCENT_COLOR]?.let { _accentColor.value = it }
        prefs[KEY_CUSTOM_ACCENT_COLOR]?.let { _customAccentColor.value = it }
        prefs[KEY_STEAMGRIDDB_API_TOKEN]?.let { _steamGridDbApiToken.value = it }
        prefs[KEY_DEFAULT_EXPORT_AUTHOR]?.let { _defaultExportAuthor.value = it }
        prefs[KEY_WELCOME_TOUR_COMPLETED_VERSION]?.let { _welcomeTourCompletedVersion.value = it }
        MacroPadSettings.loadFrom(prefs)
        UpdateManager.loadFrom(prefs)
    }

    private val optionalDataStore: DataStore<Preferences>?
        get() = if (::dataStore.isInitialized) dataStore else null

    fun setWelcomeTourCompletedVersion(value: Int) {
        updateSettingPref(
            KEY_WELCOME_TOUR_COMPLETED_VERSION,
            value,
            _welcomeTourCompletedVersion,
            scope,
            optionalDataStore,
            TAG,
            "setWelcomeTourCompletedVersion",
        )
    }

    fun resetAllTutorials() {
        AppLog.d(TAG, "resetAllTutorials()")
        _welcomeTourCompletedVersion.value = 0
        scope.launch {
            optionalDataStore?.edit { prefs ->
                prefs[KEY_WELCOME_TOUR_COMPLETED_VERSION] = 0
            }
        }
    }

    fun setExcludeFromRecents(value: Boolean) {
        updateSettingPref(KEY_EXCLUDE_FROM_RECENTS, value, _excludeFromRecents, scope, optionalDataStore, TAG, "setExcludeFromRecents")
    }

    @Volatile
    var onThemeChangedListener: (() -> Unit)? = null

    @Volatile
    var onSettingsChangedListener: (() -> Unit)? = null

    fun setAccentColor(argb: Int) {
        updateSettingPref(KEY_ACCENT_COLOR, argb, _accentColor, scope, optionalDataStore, TAG, "setAccentColor")
        onThemeChangedListener?.invoke()
    }

    fun setCustomAccentColor(argb: Int) {
        updateSettingPref(KEY_CUSTOM_ACCENT_COLOR, argb, _customAccentColor, scope, optionalDataStore, TAG, "setCustomAccentColor")
    }

    fun setThemeMode(value: ThemeMode) {
        updateEnumSettingPref(
            KEY_THEME_MODE,
            value,
            _themeMode,
            scope,
            optionalDataStore,
            TAG,
            "setThemeMode",
            onChanged = { onThemeChangedListener?.invoke() },
        )
    }

    fun setOverlayAtBottom(value: Boolean) {
        updateSettingPref(KEY_OVERLAY_AT_BOTTOM, value, _overlayAtBottom, scope, optionalDataStore, TAG, "setOverlayAtBottom")
    }

    fun setOverlayFadeOut(value: Boolean) {
        updateSettingPref(KEY_OVERLAY_FADE_OUT, value, _overlayFadeOut, scope, optionalDataStore, TAG, "setOverlayFadeOut")
    }

    fun setSteamGridDbApiToken(value: String) {
        updateSettingPref(
            KEY_STEAMGRIDDB_API_TOKEN,
            value,
            _steamGridDbApiToken,
            scope,
            optionalDataStore,
            TAG,
            "setSteamGridDbApiToken(redacted)",
            onChanged = { onSettingsChangedListener?.invoke() },
        )
    }

    fun setDefaultExportAuthor(value: String) {
        updateSettingPref(
            KEY_DEFAULT_EXPORT_AUTHOR,
            value,
            _defaultExportAuthor,
            scope,
            optionalDataStore,
            TAG,
            "setDefaultExportAuthor",
        )
    }

    // Mirror setters + session save/restore live in [MirrorSettings].

    fun setAppLanguage(value: AppLanguage) {
        updateEnumSettingPref(KEY_APP_LANGUAGE, value, _appLanguage, scope, optionalDataStore, TAG, "setAppLanguage")
    }

    fun setLogLevel(value: AppLog.Level) {
        AppLog.d(TAG, "setLogLevel($value)")
        AppLog.level = value
        val ds = optionalDataStore ?: return
        scope.launch {
            try {
                ds.edit { prefs ->
                    prefs[KEY_LOG_LEVEL] = value.name
                }
            } catch (e: Exception) {
                AppLog.e(TAG, "Failed to persist setting key ${KEY_LOG_LEVEL.name}: $e")
            }
        }
    }

    // Keyboard setters live in [KeyboardSettings]; touchpad setters in [TouchpadSettings].
    // MacroPad gamepad-swap + snap-alignment setters + saveMacroPadData live in [MacroPadSettings].

    // Mirror session state save/restore lives in [MirrorSettings].

    // ── Bulk export/import for config files ──────────────────────────────────

    /**
     * Snapshots all exportable settings from DataStore, grouped by section name.
     * Each value is converted to a [JsonElement] so ConfigManager can serialise it directly.
     */
    suspend fun exportGroupedSettings(): Map<String, Map<String, JsonElement>> {
        AppLog.d(TAG, "exportGroupedSettings")
        val prefs = dataStore.data.catch { emit(emptyPreferences()) }.first()
        val result = mutableMapOf<String, Map<String, JsonElement>>()
        for ((section, keys) in SECTION_MAP) {
            val entries = mutableMapOf<String, JsonElement>()
            for (key in keys) {
                val raw = prefs[key] ?: continue
                entries[key.name] =
                    when (raw) {
                        is Boolean -> JsonPrimitive(raw)
                        is Int -> JsonPrimitive(raw)
                        is Float -> JsonPrimitive(raw)
                        is String -> JsonPrimitive(raw)
                        else -> continue
                    }
            }
            if (entries.isNotEmpty()) result[section] = entries
        }
        return result
    }

    /**
     * Writes all settings from [sections] into DataStore in a single edit.
     * The existing `.collect {}` in [init] automatically re-hydrates every [StateFlow]
     * after the edit completes — no manual setter calls needed.
     */
    suspend fun importGroupedSettingsAwait(sections: Map<String, Map<String, JsonElement>>) {
        AppLog.i(TAG, "importGroupedSettingsAwait: sections=${sections.keys}")
        val updatedPrefs =
            dataStore.edit { prefs ->
                for ((_, entries) in sections) {
                    for ((keyName, element) in entries) {
                        if (element !is JsonPrimitive) continue
                        val key = KEY_BY_NAME[keyName]
                        if (key == null) {
                            AppLog.w(TAG, "importGroupedSettings: unknown key '$keyName', skipping")
                            continue
                        }
                        @Suppress("UNCHECKED_CAST")
                        when (key) {
                            in BOOLEAN_KEYS -> {
                                element.booleanOrNull?.let { prefs[key as Preferences.Key<Boolean>] = it }
                            }

                            in INT_KEYS -> {
                                element.intOrNull?.let { prefs[key as Preferences.Key<Int>] = it }
                            }

                            in FLOAT_KEYS -> {
                                element.floatOrNull?.let { prefs[key as Preferences.Key<Float>] = it }
                            }

                            in STRING_KEYS -> {
                                element.contentOrNull?.let { prefs[key as Preferences.Key<String>] = it }
                            }
                        }
                    }
                }
            }
        applyLoadedPrefs(updatedPrefs)
    }

    internal fun internalBackupsFile(filesDir: File): File = File(File(filesDir, INTERNAL_BACKUPS_DIR), INTERNAL_BACKUPS_FILENAME)

    private fun writeBackupsFile(
        file: File,
        backups: List<InternalBackup>,
    ) {
        synchronized(backupsPersistLock) {
            val dir = file.parentFile
            if (dir != null && !dir.exists()) {
                dir.mkdirs()
            }
            val encoded = backupsJson.encodeToString(backups)
            val tmpFile = File(file.parentFile, "${file.name}$INTERNAL_BACKUPS_TMP_SUFFIX")
            tmpFile.writeText(encoded)
            if (!tmpFile.renameTo(file)) {
                file.writeText(encoded)
                tmpFile.delete()
            }
        }
    }

    private suspend fun ensureInternalBackupsLoaded(
        context: Context,
        initialPrefs: Preferences? = null,
    ) {
        val shouldScrubLegacyKey: Boolean
        synchronized(backupsLock) {
            if (isInternalBackupsLoaded) return
            val file = internalBackupsFile(context.filesDir)
            if (file.exists()) {
                val loaded = runCatching { decodeBackups(file.readText()) }.getOrElse { emptyList() }
                _internalBackups.value = loaded
                isInternalBackupsLoaded = true
                shouldScrubLegacyKey = initialPrefs?.get(KEY_INTERNAL_BACKUPS) != null
            } else {
                val legacyRaw = initialPrefs?.get(KEY_INTERNAL_BACKUPS)
                if (legacyRaw != null) {
                    val migrated = decodeBackups(legacyRaw)
                    runCatching { writeBackupsFile(file, migrated) }
                        .onSuccess {
                            AppLog.i(TAG, "Migrated ${migrated.size} internal backup(s) from DataStore to ${file.name}")
                        }.onFailure { err ->
                            AppLog.e(TAG, "Failed to migrate internal backups to file: ${err.message}", err)
                        }
                    _internalBackups.value = migrated
                    isInternalBackupsLoaded = true
                    shouldScrubLegacyKey = file.exists()
                } else {
                    _internalBackups.value = emptyList()
                    isInternalBackupsLoaded = true
                    shouldScrubLegacyKey = false
                }
            }
        }
        if (shouldScrubLegacyKey && ::dataStore.isInitialized) {
            runCatching {
                dataStore.edit { mutPrefs ->
                    mutPrefs.remove(KEY_INTERNAL_BACKUPS)
                }
            }.onFailure { err ->
                AppLog.w(TAG, "Failed to scrub legacy internal_backups key from DataStore: ${err.message}")
            }
        }
    }

    private fun decodeBackups(jsonStr: String?): List<InternalBackup> {
        if (jsonStr == null) return emptyList()
        return runCatching {
            backupsJson.decodeFromString<List<InternalBackup>>(jsonStr)
        }.getOrElse { e ->
            AppLog.w(TAG, "Failed to decode internal backups list: ${e.javaClass.simpleName} - ${e.message}")
            emptyList()
        }
    }

    suspend fun saveBackup(backup: InternalBackup) {
        AppLog.d(TAG, "saveBackup: date=${backup.dateString}")
        val filesDir = appFilesDir
        if (filesDir != null && !isInternalBackupsLoaded) {
            val prefs =
                if (::dataStore.isInitialized) {
                    dataStore.data.catch { emit(emptyPreferences()) }.first()
                } else {
                    null
                }
            synchronized(backupsLock) {
                if (!isInternalBackupsLoaded) {
                    val file = internalBackupsFile(filesDir)
                    val initial =
                        when {
                            file.exists() -> runCatching { decodeBackups(file.readText()) }.getOrElse { emptyList() }
                            prefs?.get(KEY_INTERNAL_BACKUPS) != null -> decodeBackups(prefs[KEY_INTERNAL_BACKUPS])
                            else -> emptyList()
                        }
                    _internalBackups.value = initial
                    isInternalBackupsLoaded = true
                }
            }
        }
        val newList =
            synchronized(backupsLock) {
                val updated =
                    (_internalBackups.value.filter { it.dateString != backup.dateString } + backup)
                        .sortedByDescending { it.timestampMs }
                        .take(MAX_INTERNAL_BACKUPS)
                _internalBackups.value = updated
                updated
            }
        if (filesDir != null) {
            withContext(Dispatchers.IO) {
                runCatching {
                    writeBackupsFile(internalBackupsFile(filesDir), newList)
                }.onFailure { err ->
                    AppLog.e(TAG, "Failed to write internal backups file: ${err.message}", err)
                }
            }
            if (::dataStore.isInitialized) {
                runCatching {
                    dataStore.edit { prefs ->
                        if (prefs.contains(KEY_INTERNAL_BACKUPS)) {
                            prefs.remove(KEY_INTERNAL_BACKUPS)
                        }
                    }
                }
            }
        } else if (::dataStore.isInitialized) {
            dataStore.edit { prefs ->
                prefs[KEY_INTERNAL_BACKUPS] = backupsJson.encodeToString(newList)
            }
        }
    }

    private suspend fun triggerAutoBackupIfNeeded(context: Context) {
        try {
            val currentDateStr =
                LocalDate
                    .now()
                    .toString()
            val alreadyHasBackup = _internalBackups.value.any { it.dateString == currentDateStr }
            if (alreadyHasBackup) {
                AppLog.d(TAG, "Auto-backup already exists for today ($currentDateStr), skipping.")
                return
            }

            AppLog.i(TAG, "Creating automatic daily configuration backup for $currentDateStr")
            val metadata =
                ConfigManager.defaultMetadata(context).copy(
                    author = null,
                    description = null,
                )
            val export = ConfigManager.buildExport(metadata)
            val backup =
                InternalBackup(
                    dateString = currentDateStr,
                    timestampMs = System.currentTimeMillis(),
                    export = export,
                )
            saveBackup(backup)
            AppLog.i(TAG, "Automatic daily backup saved successfully.")
        } catch (e: Exception) {
            AppLog.e(TAG, "Failed to create automatic daily backup", e)
        }
    }
}
