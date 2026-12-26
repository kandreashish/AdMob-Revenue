package com.lavish.admob.data

import com.russhwolf.settings.Settings
import com.lavish.admob.model.AccountSummary
import com.lavish.admob.model.AnalyticsRange
import com.lavish.admob.model.AnalyticsSummary
import com.lavish.admob.model.AppMonetization
import com.lavish.admob.model.AutoRefreshInterval
import com.lavish.admob.model.BackgroundSyncInterval
import com.lavish.admob.model.HourlyLogEntry
import com.lavish.admob.model.PastPayout
import com.lavish.admob.model.SyncLogStatus
import com.lavish.admob.model.ThemeMode
import com.lavish.admob.model.TimeRange
import com.lavish.admob.model.UserSession
import com.lavish.admob.model.WalletSummary
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.toLocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import com.lavish.admob.model.MetricIncreaseSnapshot
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.lavish.admob.analytics.MixpanelTracker
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class AdMobRepository(
    private val settings: Settings? = createDefaultSettings(),
    /** Large blobs (report history) live in files, not Settings. null → fall back to Settings (tests). */
    private val cacheFiles: CacheFileStore? = createCacheFileStore(),
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default),
    val tracker: MixpanelTracker = MixpanelTracker.instance
) {
    companion object {
        private const val KEY_IS_LOGGED_IN = "solarad_is_logged_in"
        private const val KEY_USER_NAME = "solarad_user_name"
        private const val KEY_USER_EMAIL = "solarad_user_email"
        private const val KEY_PUBLISHER_ID = "solarad_publisher_id"
        private const val KEY_ACCESS_TOKEN = "solarad_access_token"
        private const val KEY_AUTO_REFRESH_INTERVAL = "solarad_auto_refresh_interval"
        private const val KEY_THEME_MODE = "solarad_theme_mode"
        private const val KEY_SHOW_HERO_ESTIMATE = "solarad_show_hero_estimate"
        private const val KEY_USER_AVATAR_URL = "solarad_user_avatar_url"
        private const val KEY_CACHE_SUMMARY = "solarad_cache_summary"
        private const val KEY_CACHE_TODAY_SUMMARY = "solarad_cache_today_summary"
        private const val KEY_CACHE_ALL_APPS = "solarad_cache_all_apps"
        private const val KEY_CACHE_ANALYTICS = "solarad_cache_analytics"
        private const val KEY_CACHE_WALLET = "solarad_cache_wallet"
        private const val KEY_CACHE_REPORT_ROWS = "solarad_cache_report_rows"
        private const val KEY_CACHE_REGISTERED_APPS = "solarad_cache_registered_apps"
        private const val KEY_CACHE_TIMESTAMP = "solarad_cache_timestamp"
        private const val KEY_CUSTOM_DAILY_GOAL = "solarad_custom_daily_goal"
        private const val KEY_REFRESH_TOKEN = "solarad_oauth_refresh_token"
        private const val KEY_REPORTING_TZ = "solarad_reporting_timezone"
        private const val KEY_CACHE_ROWS_HASH = "solarad_cache_report_rows_hash"
        private const val KEY_CACHE_REG_APPS_HASH = "solarad_cache_registered_apps_hash"
        private const val KEY_REPORT_PREFERENCES = "solarad_report_preferences"
        private const val KEY_BACKGROUND_SYNC_ENABLED = "solarad_background_sync_enabled"
        private const val KEY_BACKGROUND_SYNC_INTERVAL_MINUTES = "solarad_background_sync_interval_minutes"
        private const val KEY_HOURLY_LOGS = "solarad_hourly_logs"
        private const val KEY_HIDDEN_APP_IDS = "solarad_hidden_app_ids"
        private const val KEY_LAST_SEEN_TODAY_DATE = "solarad_last_seen_today_date"
        private const val KEY_LAST_SEEN_TODAY_SUMMARY = "solarad_last_seen_today_summary"
        private const val KEY_LAST_SEEN_TODAY_APPS = "solarad_last_seen_today_apps"
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    private inline fun <reified T> loadCachedList(key: String): List<T> {
        val raw = settings?.getStringOrNull(key) ?: return emptyList()
        return try {
            json.decodeFromString<List<T>>(raw)
        } catch (_: Exception) {
            emptyList()
        }
    }

    private inline fun <reified T> loadCachedObject(key: String, default: () -> T): T {
        val raw = settings?.getStringOrNull(key) ?: return default()
        return try {
            json.decodeFromString<T>(raw)
        } catch (_: Exception) {
            default()
        }
    }

    private inline fun <reified T> loadCachedObjectOrNull(key: String): T? {
        val raw = settings?.getStringOrNull(key) ?: return null
        return try {
            json.decodeFromString<T>(raw)
        } catch (_: Exception) {
            null
        }
    }

    private val apiClient = AdMobApiClient()
    @kotlin.concurrent.Volatile private var currentAccessToken: String? = settings?.getStringOrNull(KEY_ACCESS_TOKEN)

    // Large caches (full report history) are decoded off the main thread so the first frame isn't blocked.
    // The small, pre-aggregated caches below (summary/apps/analytics/wallet) stay synchronous so
    // the Today screen still renders instantly with real numbers.
    @kotlin.concurrent.Volatile private var cachedReportRows: List<AdMobReportRow> = emptyList()
    private val _reportRows = MutableStateFlow<List<AdMobReportRow>>(emptyList())
    val reportRows: StateFlow<List<AdMobReportRow>> = _reportRows.asStateFlow()

    @kotlin.concurrent.Volatile private var cachedRegisteredApps: List<AppMonetization> = emptyList()

    /** Completes once the heavy disk caches are decoded. Anything that reads/replaces them awaits this first. */
    private val diskCacheLoaded = kotlinx.coroutines.CompletableDeferred<Unit>()

    /**
     * Reads a large cached list from its file. If only the legacy Settings copy exists (pre-migration
     * install), it is decoded, moved into a file and removed from Settings so prefs stay small.
     */
    private inline fun <reified T> loadLargeList(key: String): List<T> {
        val files = cacheFiles ?: return loadCachedList(key)
        files.read(key)?.let { raw ->
            return try { json.decodeFromString<List<T>>(raw) } catch (_: Exception) { emptyList() }
        }
        val legacy = settings?.getStringOrNull(key) ?: return emptyList()
        val decoded = try { json.decodeFromString<List<T>>(legacy) } catch (_: Exception) { emptyList() }
        if (files.write(key, legacy)) settings.remove(key)
        return decoded
    }

    /** Writes a large blob to its file (or Settings when no file store). Returns true on success. */
    private fun storeLarge(key: String, content: String): Boolean {
        val files = cacheFiles
        if (files == null) {
            settings?.putString(key, content); return settings != null
        }
        val ok = files.write(key, content)
        if (ok) settings?.remove(key)
        return ok
    }

    private fun hasLarge(key: String): Boolean =
        cacheFiles?.exists(key) == true || settings?.hasKey(key) == true

    init {
        scope.launch {
            try {
                val rows = loadLargeList<AdMobReportRow>(KEY_CACHE_REPORT_ROWS)
                val registered = loadLargeList<AppMonetization>(KEY_CACHE_REGISTERED_APPS)
                cachedReportRows = rows
                cachedRegisteredApps = registered
                _reportRows.value = rows
            } finally {
                diskCacheLoaded.complete(Unit)
            }
        }
    }
    @kotlin.concurrent.Volatile private var activePublisherId: String = settings?.getString(KEY_PUBLISHER_ID, "") ?: ""

    // AdMob reports are dated in the account's reporting time zone. All "today" math must use it,
    // otherwise Today/Yesterday shift by a day for users far from the account TZ (e.g. IST vs PST).
    @kotlin.concurrent.Volatile private var reportingTimeZoneId: String? = settings?.getStringOrNull(KEY_REPORTING_TZ)

    /** Bumped on logout so in-flight fetches from the previous session are discarded. */
    @kotlin.concurrent.Volatile private var sessionGeneration: Int = 0

    fun reportingTimeZone(): TimeZone =
        reportingTimeZoneId?.let { runCatching { TimeZone.of(it) }.getOrNull() } ?: TimeZone.currentSystemDefault()

    fun currentCustomEndDate(): kotlinx.datetime.LocalDate? = customEndDate

    fun accountToday(): LocalDate {
        return Clock.System.now().toLocalDateTime(reportingTimeZone()).date
    }

    private val _session = MutableStateFlow(
        if (settings?.getBoolean(KEY_IS_LOGGED_IN, false) == true) {
            UserSession(
                isLoggedIn = true,
                userName = settings.getString(KEY_USER_NAME, "AdMob Publisher"),
                email = settings.getString(KEY_USER_EMAIL, ""),
                publisherId = settings.getString(KEY_PUBLISHER_ID, ""),
                avatarUrl = settings.getStringOrNull(KEY_USER_AVATAR_URL)
            )
        } else {
            UserSession(
                isLoggedIn = false,
                userName = "",
                email = "",
                publisherId = "",
                avatarUrl = null
            )
        }
    )
    val session: StateFlow<UserSession> = _session.asStateFlow()

    private val _authError = MutableStateFlow<String?>(null)
    val authError: StateFlow<String?> = _authError.asStateFlow()

    private val _selectedTimeRange = MutableStateFlow(TimeRange.TODAY)
    val selectedTimeRange: StateFlow<TimeRange> = _selectedTimeRange.asStateFlow()

    private val _customDailyGoal = MutableStateFlow<Double?>(
        settings?.getDoubleOrNull(KEY_CUSTOM_DAILY_GOAL)?.takeIf { it > 0.0 }
    )
    val customDailyGoal: StateFlow<Double?> = _customDailyGoal.asStateFlow()

    private val _accountSummary = MutableStateFlow(
        loadCachedObjectOrNull<AccountSummary>(KEY_CACHE_TODAY_SUMMARY)
            ?: loadCachedObject<AccountSummary>(KEY_CACHE_SUMMARY) { createEmptySummary() }
    )
    val accountSummary: StateFlow<AccountSummary> = _accountSummary.asStateFlow()

    /** Always reflects TimeRange.TODAY regardless of the active UI filter (used by widgets). */
    private val _todaySummary = MutableStateFlow(
        loadCachedObject<AccountSummary>(KEY_CACHE_TODAY_SUMMARY) { createEmptySummary() }
    )
    val todaySummary: StateFlow<AccountSummary> = _todaySummary.asStateFlow()

    private val _allApps = MutableStateFlow<List<AppMonetization>>(
        loadCachedList(KEY_CACHE_ALL_APPS)
    )
    val allApps: StateFlow<List<AppMonetization>> = _allApps.asStateFlow()

    private fun loadHiddenAppIds(): Set<String> {
        val raw = settings?.getStringOrNull(KEY_HIDDEN_APP_IDS) ?: return emptySet()
        return try {
            json.decodeFromString<Set<String>>(raw)
        } catch (_: Exception) {
            emptySet()
        }
    }

    private val _hiddenAppIds = MutableStateFlow<Set<String>>(loadHiddenAppIds())
    val hiddenAppIds: StateFlow<Set<String>> = _hiddenAppIds.asStateFlow()

    fun setAppHidden(appId: String, hidden: Boolean) {
        val updated = if (hidden) _hiddenAppIds.value + appId else _hiddenAppIds.value - appId
        _hiddenAppIds.value = updated
        settings?.putString(KEY_HIDDEN_APP_IDS, json.encodeToString(updated))
    }

    fun toggleAppHidden(appId: String) {
        setAppHidden(appId, appId !in _hiddenAppIds.value)
    }

    private val _selectedAnalyticsRange = MutableStateFlow(AnalyticsRange.DAYS_7)
    val selectedAnalyticsRange: StateFlow<AnalyticsRange> = _selectedAnalyticsRange.asStateFlow()

    private val _analytics = MutableStateFlow(
        loadCachedObject<AnalyticsSummary>(KEY_CACHE_ANALYTICS) { createEmptyAnalytics() }
    )
    val analytics: StateFlow<AnalyticsSummary> = _analytics.asStateFlow()

    private val _wallet = MutableStateFlow(
        loadCachedObject<WalletSummary>(KEY_CACHE_WALLET) { createEmptyWallet() }
    )
    val wallet: StateFlow<WalletSummary> = _wallet.asStateFlow()

    private val _isRefreshing = MutableStateFlow(false)
    val isRefreshing: StateFlow<Boolean> = _isRefreshing.asStateFlow()

    fun setRefreshing(refreshing: Boolean) {
        _isRefreshing.value = refreshing
    }

    private val _isOffline = MutableStateFlow(false)
    val isOffline: StateFlow<Boolean> = _isOffline.asStateFlow()

    private data class RangeIncreaseState(
        val baselineSummary: AccountSummary,
        val baselineAppRevenues: Map<String, Double>,
        val previousSummary: AccountSummary? = null,
        val previousAppRevenues: Map<String, Double> = emptyMap(),
        val revision: Long = 0L,
        val dismissedRevision: Long = 0L,
        val acknowledged: Boolean = false,
        val customStart: LocalDate? = null,
        val customEnd: LocalDate? = null
    ) {
        fun toSnapshot(range: TimeRange): MetricIncreaseSnapshot = MetricIncreaseSnapshot(
            range = range,
            previousSummary = previousSummary,
            previousAppRevenues = previousAppRevenues,
            revision = revision,
            dismissedRevision = dismissedRevision
        )
    }

    private data class IncreaseBook(
        val activeRange: TimeRange = TimeRange.TODAY,
        val trackers: Map<TimeRange, RangeIncreaseState> = emptyMap(),
        val nextRevision: Long = 1L
    ) {
        fun activeSnapshot(): MetricIncreaseSnapshot =
            trackers[activeRange]?.toSnapshot(activeRange)
                ?: MetricIncreaseSnapshot(range = activeRange)
    }

    val hasOfflineCache: Boolean
        get() = cachedReportRows.isNotEmpty() || _allApps.value.isNotEmpty()

    private val _autoRefreshInterval = MutableStateFlow(
        AutoRefreshInterval.fromSeconds(
            settings?.getInt(KEY_AUTO_REFRESH_INTERVAL, AutoRefreshInterval.MINUTE_1.seconds)
                ?: AutoRefreshInterval.MINUTE_1.seconds
        )
    )
    val autoRefreshInterval: StateFlow<AutoRefreshInterval> = _autoRefreshInterval.asStateFlow()

    private val _reportPreferences = MutableStateFlow(
        loadCachedObject<ReportPreferences>(KEY_REPORT_PREFERENCES) { ReportPreferences() }
    )
    val reportPreferences: StateFlow<ReportPreferences> = _reportPreferences.asStateFlow()

    private val _themeMode = MutableStateFlow(
        ThemeMode.fromString(settings?.getStringOrNull(KEY_THEME_MODE))
    )
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    private val _showHeroEstimate = MutableStateFlow(
        settings?.getBoolean(KEY_SHOW_HERO_ESTIMATE, true) ?: true
    )
    val showHeroEstimate: StateFlow<Boolean> = _showHeroEstimate.asStateFlow()

    fun setShowHeroEstimate(show: Boolean) {
        if (_showHeroEstimate.value == show) return
        _showHeroEstimate.value = show
        settings?.putBoolean(KEY_SHOW_HERO_ESTIMATE, show)
    }

    private val _backgroundSyncEnabled = MutableStateFlow(
        settings?.getBoolean(KEY_BACKGROUND_SYNC_ENABLED, true) ?: true
    )
    val backgroundSyncEnabled: StateFlow<Boolean> = _backgroundSyncEnabled.asStateFlow()

    /** Platform hook (Android WorkManager) notified when the user toggles background sync. */
    var onBackgroundSyncChanged: ((Boolean) -> Unit)? = null

    fun setBackgroundSyncEnabled(enabled: Boolean) {
        if (_backgroundSyncEnabled.value == enabled) return
        _backgroundSyncEnabled.value = enabled
        settings?.putBoolean(KEY_BACKGROUND_SYNC_ENABLED, enabled)
        onBackgroundSyncChanged?.invoke(enabled)
    }

    private val _backgroundSyncInterval = MutableStateFlow(
        BackgroundSyncInterval.fromMinutes(
            settings?.getLong(KEY_BACKGROUND_SYNC_INTERVAL_MINUTES, BackgroundSyncInterval.MINUTES_15.minutes)
                ?: BackgroundSyncInterval.MINUTES_15.minutes
        )
    )
    val backgroundSyncInterval: StateFlow<BackgroundSyncInterval> = _backgroundSyncInterval.asStateFlow()

    /** Platform hook (Android WorkManager) notified when the user changes the background sync interval. */
    var onBackgroundSyncIntervalChanged: ((BackgroundSyncInterval) -> Unit)? = null

    fun setBackgroundSyncInterval(interval: BackgroundSyncInterval) {
        if (_backgroundSyncInterval.value == interval) return
        _backgroundSyncInterval.value = interval
        settings?.putLong(KEY_BACKGROUND_SYNC_INTERVAL_MINUTES, interval.minutes)
        onBackgroundSyncIntervalChanged?.invoke(interval)
    }

    private fun loadHourlyLogs(): List<HourlyLogEntry> {
        val cutoff = accountToday().minus(89, DateTimeUnit.DAY)
        return loadCachedList<HourlyLogEntry>(KEY_HOURLY_LOGS)
            .filter { entry ->
                val d = runCatching { LocalDate.parse(entry.date) }.getOrNull() ?: return@filter false
                d >= cutoff
            }
            .sortedWith(compareBy<HourlyLogEntry> { it.date }.thenBy { it.lastSyncTimestampMs })
    }

    private val _hourlyLogs = MutableStateFlow<List<HourlyLogEntry>>(loadHourlyLogs())
    val hourlyLogs: StateFlow<List<HourlyLogEntry>> = _hourlyLogs.asStateFlow()

    internal fun recordHourlyLog(
        success: Boolean,
        source: String,
        nowMs: Long = Clock.System.now().toEpochMilliseconds()
    ) {
        val tz = reportingTimeZone()
        val localDateTime = kotlin.time.Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(tz)
        val targetDate = localDateTime.date
        val todayStr = targetDate.toString()
        val cutoff = accountToday().minus(89, DateTimeUnit.DAY)
        val currentHour = localDateTime.hour
        val summary = _todaySummary.value
        val currency = _session.value.currencySymbol.ifBlank { summary.currencySymbol }.ifBlank { "$" }

        val retainedOtherDays = _hourlyLogs.value.filter { entry ->
            if (entry.date == todayStr) return@filter false
            val d = runCatching { LocalDate.parse(entry.date) }.getOrNull() ?: return@filter false
            d >= cutoff
        }
        val todayEntries = _hourlyLogs.value.filter { it.date == todayStr }.toMutableList()
        todayEntries.add(
            HourlyLogEntry(
                date = todayStr,
                hour = currentHour,
                revenue = summary.todayRevenue,
                deltaFromPreviousHour = 0.0,
                impressions = summary.impressions,
                clicks = summary.clicks,
                ecpm = summary.ecpm,
                currencySymbol = currency,
                lastSyncTimestampMs = nowMs,
                syncCount = 1,
                status = if (success) SyncLogStatus.SUCCESS else SyncLogStatus.FAILED,
                source = source
            )
        )

        val sortedToday = todayEntries.sortedBy { it.lastSyncTimestampMs }
        var previousRevenue: Double? = null
        val todayWithDeltas = sortedToday.map { entry ->
            val delta = previousRevenue?.let { entry.revenue - it } ?: entry.revenue
            previousRevenue = entry.revenue
            entry.copy(deltaFromPreviousHour = delta)
        }

        val allRetained = (retainedOtherDays + todayWithDeltas)
            .sortedWith(compareBy<HourlyLogEntry> { it.date }.thenBy { it.lastSyncTimestampMs })

        _hourlyLogs.value = allRetained
        runCatching {
            settings?.putString(KEY_HOURLY_LOGS, json.encodeToString(allRetained))
        }
    }

    // Time of the last *successful* AdMob fetch; 0 = never synced. A stored value in the future
    // (device clock was moved back) is discarded so it can't show "just now" forever.
    private val _lastRefreshTimestampMs = MutableStateFlow(
        (settings?.getLong(KEY_CACHE_TIMESTAMP, 0L) ?: 0L)
            .takeIf { it <= Clock.System.now().toEpochMilliseconds() } ?: 0L
    )
    val lastRefreshTimestampMs: StateFlow<Long> = _lastRefreshTimestampMs.asStateFlow()

    // Declared before init: the init block launches a fetch that uses these concurrently.
    var tokenRefresher: (suspend () -> String?)? = null
    /** Optional platform hook notified whenever Today's persisted summary or session changes. */
    var onTodaySummaryUpdated: ((AccountSummary, UserSession) -> Unit)? = null
    /**
     * Optional platform hook fired after every fetch attempt: true = fresh data applied,
     * false = the fetch failed (offline, auth error, API error). Fired before
     * [onTodaySummaryUpdated] on success so "last synced" is stamped before widgets redraw.
     */
    var onSyncResult: ((success: Boolean) -> Unit)? = null
    @kotlin.concurrent.Volatile private var recomputeJob: kotlinx.coroutines.Job? = null
    private val recomputeMutex = Mutex()
    private val fetchMutex = Mutex()
    private val hourlyLogMutex = Mutex()
    private val tokenRefreshMutex = Mutex()
    @kotlin.concurrent.Volatile private var refreshJob: kotlinx.coroutines.Job? = null
    @kotlin.concurrent.Volatile private var pendingCacheClearJob: kotlinx.coroutines.Job? = null
    @kotlin.concurrent.Volatile private var lastSnapshotSignature: String? = null
    @kotlin.concurrent.Volatile private var computedSummaryRange: TimeRange = TimeRange.TODAY
    @kotlin.concurrent.Volatile private var hasRecomputedFromRows: Boolean = false
    @kotlin.concurrent.Volatile private var lastPersistedSeenKey: String? = null
    private var customStartDate: kotlinx.datetime.LocalDate? = null
    private var customEndDate: kotlinx.datetime.LocalDate? = null

    private val _increaseBook = MutableStateFlow(IncreaseBook())
    private val _metricIncrease = MutableStateFlow(MetricIncreaseSnapshot())
    val metricIncrease: StateFlow<MetricIncreaseSnapshot> = _metricIncrease.asStateFlow()
    private val autoDismissJobs = mutableMapOf<TimeRange, Pair<Long, Job>>()

    private inline fun mutateIncreaseBook(crossinline transform: (IncreaseBook) -> IncreaseBook) {
        _increaseBook.update(transform)
        _metricIncrease.update { _increaseBook.value.activeSnapshot() }
    }

    private fun metricsDiffer(a: AccountSummary, b: AccountSummary): Boolean =
        a.todayRevenue != b.todayRevenue ||
            a.ecpm != b.ecpm ||
            a.impressions != b.impressions ||
            a.ctr != b.ctr ||
            a.clicks != b.clicks ||
            a.currencyCode != b.currencyCode

    private fun hasMetricData(summary: AccountSummary): Boolean =
        summary.todayRevenue > 0.0 || summary.impressions > 0 || summary.clicks > 0

    private fun isSummaryFromToday(timestampMs: Long = _lastRefreshTimestampMs.value): Boolean {
        if (timestampMs <= 0L) return false
        val syncDate = kotlin.time.Instant.fromEpochMilliseconds(timestampMs)
            .toLocalDateTime(reportingTimeZone()).date
        return syncDate == accountToday()
    }

    private fun initializeIncreaseTrackingFromCache() {
        if (!_session.value.isLoggedIn) return
        val todayStr = accountToday().toString()
        val savedDate = settings?.getStringOrNull(KEY_LAST_SEEN_TODAY_DATE)
        val savedSummary = if (savedDate == todayStr) {
            loadCachedObjectOrNull<AccountSummary>(KEY_LAST_SEEN_TODAY_SUMMARY)
        } else {
            null
        }
        val savedApps = if (savedDate == todayStr) {
            loadCachedObjectOrNull<Map<String, Double>>(KEY_LAST_SEEN_TODAY_APPS) ?: emptyMap()
        } else {
            emptyMap()
        }

        val cachedToday = loadCachedObjectOrNull<AccountSummary>(KEY_CACHE_TODAY_SUMMARY)
            ?: _accountSummary.value.takeIf { it.periodDays == 1 }
        val cachedTodayIsFresh = isSummaryFromToday() && cachedToday != null
        val cachedAppsMap = _allApps.value.associate { it.id to it.todayRevenue }
        val cachedAppsAreToday = cachedTodayIsFresh && _accountSummary.value.periodDays == 1

        val baselineSummary = savedSummary ?: cachedToday.takeIf { cachedTodayIsFresh }
        val baselineApps = if (savedSummary != null) {
            savedApps
        } else if (cachedAppsAreToday) {
            cachedAppsMap
        } else {
            emptyMap()
        }

        if (baselineSummary != null) {
            var book = IncreaseBook(
                activeRange = _selectedTimeRange.value,
                trackers = mapOf(
                    TimeRange.TODAY to RangeIncreaseState(
                        baselineSummary = baselineSummary,
                        baselineAppRevenues = baselineApps,
                        acknowledged = savedSummary != null
                    )
                ),
                nextRevision = 1L
            )
            if (savedSummary != null && cachedToday != null && cachedTodayIsFresh) {
                val effectiveApps = if (cachedAppsAreToday && cachedAppsMap.isNotEmpty()) cachedAppsMap else savedApps
                if (metricsDiffer(savedSummary, cachedToday) || savedApps != effectiveApps) {
                    book = book.copy(
                        trackers = mapOf(
                            TimeRange.TODAY to RangeIncreaseState(
                                baselineSummary = cachedToday,
                                baselineAppRevenues = effectiveApps,
                                previousSummary = savedSummary,
                                previousAppRevenues = savedApps,
                                revision = 1L,
                                acknowledged = false
                            )
                        ),
                        nextRevision = 2L
                    )
                }
            }
            _increaseBook.value = book
            _metricIncrease.value = book.activeSnapshot()
        }
    }

    init {
        initializeIncreaseTrackingFromCache()
        if (_session.value.isLoggedIn) {
            val email = _session.value.email
            val pubId = _session.value.publisherId
            val distinctId = if (email.isNotBlank()) email else pubId
            if (distinctId.isNotBlank()) {
                tracker.identify(
                    userId = distinctId,
                    properties = mapOf(
                        "\$name" to _session.value.userName,
                        "\$email" to email,
                        "\$avatar" to (_session.value.avatarUrl ?: ""),
                        "publisher_id" to pubId
                    )
                )
            }
            val initialSummary = _accountSummary.value
            if (initialSummary.todayRevenue > 0.0) {
                tracker.trackRevenueSnapshot(
                    todayRevenue = initialSummary.todayRevenue,
                    yesterdayRevenue = initialSummary.yesterdayRevenue,
                    dailyGoal = initialSummary.dailyGoal,
                    dailyGoalProgress = initialSummary.dailyGoalProgress,
                    deltaAmount = initialSummary.deltaAmount,
                    deltaPercentage = initialSummary.deltaPercentage,
                    ecpm = initialSummary.ecpm,
                    impressions = initialSummary.impressions,
                    clicks = initialSummary.clicks,
                    currency = initialSummary.currencyCode.ifBlank { "USD" },
                    appsCount = _allApps.value.size,
                    topEarningAppName = _allApps.value.maxByOrNull { it.todayRevenue }?.name
                )
            }
        }

        // If restored from persisted session with an access token, fetch real data in background
        if (_session.value.isLoggedIn && !currentAccessToken.isNullOrBlank()) {
            // Must flip isRefreshing like refreshRealData(): otherwise the UI (Live Sync pill,
            // pull-to-refresh spinner) never learns this startup sync is running, and since it
            // occupies refreshJob, the auto-refresh single-flight check skips silently.
            _isRefreshing.value = true
            refreshJob = scope.launch {
                try {
                    val token = currentAccessToken ?: return@launch
                    fetchAndApplyRealData(token, _session.value.userName, _session.value.email)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (hasOfflineCache && isNetworkFailure(e)) {
                        _isOffline.value = true
                        recomputeSummary()
                    }
                } finally {
                    _isRefreshing.value = false
                }
            }
        }
    }


    /** Cancels all background work owned by this repository (call when its owner is destroyed). */
    fun close() {
        scope.cancel()
    }

    fun getCurrentToken(): String? = currentAccessToken

    fun updateAccessToken(newToken: String) {
        val cleanToken = newToken.trim()
        if (cleanToken.isNotBlank()) {
            currentAccessToken = cleanToken
            settings?.putString(KEY_ACCESS_TOKEN, cleanToken)
            _authError.value = null
        }
    }

    fun getStoredRefreshToken(): String? = settings?.getStringOrNull(KEY_REFRESH_TOKEN)

    fun saveRefreshToken(token: String) {
        val cleanToken = token.trim()
        if (cleanToken.isNotBlank()) {
            settings?.putString(KEY_REFRESH_TOKEN, cleanToken)
        }
    }

    fun clearRefreshToken() {
        settings?.remove(KEY_REFRESH_TOKEN)
    }

    fun getCustomClientId(): String? = settings?.getStringOrNull("solarad_custom_client_id")

    fun saveCustomClientId(id: String) {
        val clean = id.trim()
        if (clean.isNotBlank()) {
            settings?.putString("solarad_custom_client_id", clean)
        } else {
            settings?.remove("solarad_custom_client_id")
        }
    }

    fun getCustomClientSecret(): String? = settings?.getStringOrNull("addash_custom_client_secret")

    fun saveCustomClientSecret(secret: String) {
        val clean = secret.trim()
        if (clean.isNotBlank()) {
            settings?.putString("addash_custom_client_secret", clean)
        } else {
            settings?.remove("addash_custom_client_secret")
        }
    }

    fun clearAuthError() {
        _authError.value = null
    }

    fun setAuthError(message: String) {
        _authError.value = message
    }

    fun setAutoRefreshInterval(interval: AutoRefreshInterval) {
        _autoRefreshInterval.value = interval
        settings?.putInt(KEY_AUTO_REFRESH_INTERVAL, interval.seconds)
        tracker.trackAutoRefreshIntervalChanged(interval.seconds)
    }

    fun setCustomDailyGoal(goal: Double?) {
        if (goal != null && goal > 0.0) {
            _customDailyGoal.value = goal
            settings?.putDouble(KEY_CUSTOM_DAILY_GOAL, goal)
            tracker.trackDailyGoalUpdated(goal, _session.value.currencySymbol)
        } else {
            _customDailyGoal.value = null
            settings?.remove(KEY_CUSTOM_DAILY_GOAL)
        }
        recomputeSummary(persist = true)
    }


    /**
     * Heavy aggregation runs on Dispatchers.Default. Each new request waits for the previous one
     * (cancelAndJoin) so an older computation can never publish after a newer one.
     */
    private fun recomputeSummary(persist: Boolean = false) {
        val generation = sessionGeneration
        val previous = recomputeJob
        recomputeJob = scope.launch {
            previous?.cancelAndJoin()
            diskCacheLoaded.await()
            recomputeMutex.withLock {
                if (generation != sessionGeneration) return@withLock
                recomputeSummaryNow(persist)
            }
        }
    }

    private fun recomputeSummaryNow(persist: Boolean) {
        if (cachedReportRows.isNotEmpty()) {
            val range = _selectedTimeRange.value
            val today = accountToday()
            val summary = AdMobApiClient.computeAccountSummary(
                rows = cachedReportRows,
                range = range,
                today = today,
                publisherId = activePublisherId.ifBlank { "AdMob" },
                currencyCode = _session.value.currencyCode,
                currencySymbol = _session.value.currencySymbol,
                customStartDate = customStartDate,
                customEndDate = customEndDate,
                customDailyGoal = _customDailyGoal.value
            )
            _accountSummary.value = if (_isOffline.value) {
                summary.copy(lastSyncTime = "Offline • Cached Data")
            } else {
                summary
            }
            computedSummaryRange = range
            hasRecomputedFromRows = true
            val todayOnly = if (range == TimeRange.TODAY) {
                _accountSummary.value
            } else {
                val rawToday = AdMobApiClient.computeAccountSummary(
                    rows = cachedReportRows,
                    range = TimeRange.TODAY,
                    today = today,
                    publisherId = activePublisherId.ifBlank { "AdMob" },
                    currencyCode = _session.value.currencyCode,
                    currencySymbol = _session.value.currencySymbol,
                    customDailyGoal = _customDailyGoal.value
                )
                if (_isOffline.value) rawToday.copy(lastSyncTime = "Offline • Cached Data") else rawToday
            }
            _todaySummary.value = todayOnly
            val computedApps = AdMobApiClient.computeAppsMonetization(
                rows = cachedReportRows,
                registeredApps = cachedRegisteredApps,
                today = today,
                range = range,
                customStartDate = customStartDate,
                customEndDate = customEndDate
            )
            _allApps.value = computedApps
            _analytics.value = AdMobApiClient.computeAnalytics(
                rows = cachedReportRows,
                range = _selectedAnalyticsRange.value,
                today = today
            )
            recordComputedRange(
                range = range,
                summary = _accountSummary.value,
                apps = computedApps,
                customStart = if (range == TimeRange.CUSTOM) customStartDate else null,
                customEnd = if (range == TimeRange.CUSTOM) customEndDate else null,
                fromLiveData = true
            )
        } else {
            val current = _accountSummary.value
            val isCustom = _customDailyGoal.value != null && _customDailyGoal.value!! > 0.0
            val baseDaily = if (isCustom) _customDailyGoal.value!! else 100.0
            val range = _selectedTimeRange.value
            val periodDays = when (range) {
                TimeRange.TODAY, TimeRange.YESTERDAY -> 1
                TimeRange.LAST_7_DAYS -> 7
                TimeRange.THIS_MONTH -> AdMobApiClient.daysInMonth(accountToday())
                TimeRange.DAYS_30 -> 30
                TimeRange.CUSTOM -> {
                    val today = accountToday()
                    val start = customStartDate ?: today.minus(29, DateTimeUnit.DAY)
                    val end = customEndDate ?: today
                    maxOf(1L, (end.toEpochDays() - start.toEpochDays()) + 1L).toInt()
                }
            }
            val periodGoal = baseDaily * periodDays
            val progress = if (periodGoal > 0.0 && current.todayRevenue > 0.0) {
                (current.todayRevenue / periodGoal).toFloat().coerceAtLeast(0f)
            } else 0f
            _accountSummary.value = current.copy(
                dailyGoal = baseDaily,
                periodGoal = periodGoal,
                periodDays = periodDays,
                dailyGoalProgress = progress,
                isCustomGoal = isCustom
            )
            computedSummaryRange = range
            val currentToday = _todaySummary.value
            val todayProgress = if (baseDaily > 0.0 && currentToday.todayRevenue > 0.0) {
                (currentToday.todayRevenue / baseDaily).toFloat().coerceAtLeast(0f)
            } else 0f
            _todaySummary.value = currentToday.copy(
                dailyGoal = baseDaily,
                periodGoal = baseDaily,
                periodDays = 1,
                dailyGoalProgress = todayProgress,
                isCustomGoal = isCustom
            )
            recordComputedRange(
                range = range,
                summary = _accountSummary.value,
                apps = _allApps.value,
                customStart = if (range == TimeRange.CUSTOM) customStartDate else null,
                customEnd = if (range == TimeRange.CUSTOM) customEndDate else null,
                fromLiveData = false
            )
        }
        if (!persist) return
        try {
            if (_selectedTimeRange.value == TimeRange.TODAY) {
                settings?.putString(KEY_CACHE_SUMMARY, json.encodeToString(_accountSummary.value))
                settings?.putString(KEY_CACHE_ALL_APPS, json.encodeToString(_allApps.value))
            }
            settings?.putString(KEY_CACHE_TODAY_SUMMARY, json.encodeToString(_todaySummary.value))
            settings?.putString(KEY_CACHE_ANALYTICS, json.encodeToString(_analytics.value))
        } catch (_: Exception) {}
        onTodaySummaryUpdated?.invoke(_todaySummary.value, _session.value)
    }

    private fun recordComputedRange(
        range: TimeRange,
        summary: AccountSummary,
        apps: List<AppMonetization>,
        customStart: LocalDate?,
        customEnd: LocalDate?,
        fromLiveData: Boolean
    ) {
        val appMap = apps.associate { it.id to it.todayRevenue }
        mutateIncreaseBook { book ->
            val existing = book.trackers[range]
            val customDatesChanged = range == TimeRange.CUSTOM &&
                existing != null &&
                (existing.customStart != customStart || existing.customEnd != customEnd)

            if (existing == null || customDatesChanged) {
                val canInit = if (range == TimeRange.TODAY) {
                    fromLiveData || isSummaryFromToday()
                } else {
                    fromLiveData || hasMetricData(summary)
                }
                if (!canInit) return@mutateIncreaseBook book
                val initial = RangeIncreaseState(
                    baselineSummary = summary,
                    baselineAppRevenues = appMap,
                    acknowledged = range != TimeRange.TODAY,
                    customStart = customStart,
                    customEnd = customEnd
                )
                return@mutateIncreaseBook book.copy(
                    trackers = book.trackers + (range to initial)
                )
            }

            if (!metricsDiffer(existing.baselineSummary, summary) && existing.baselineAppRevenues == appMap) {
                val updated = existing.copy(
                    baselineSummary = summary,
                    customStart = customStart,
                    customEnd = customEnd
                )
                return@mutateIncreaseBook book.copy(
                    trackers = book.trackers + (range to updated)
                )
            }

            // Currency resolution on initial empty placeholder should reset baseline rather than firing a fake uptick.
            if (!hasMetricData(existing.baselineSummary) &&
                existing.baselineSummary.currencyCode != summary.currencyCode &&
                existing.previousSummary == null &&
                !existing.acknowledged
            ) {
                val reset = RangeIncreaseState(
                    baselineSummary = summary,
                    baselineAppRevenues = appMap,
                    acknowledged = range != TimeRange.TODAY,
                    customStart = customStart,
                    customEnd = customEnd
                )
                return@mutateIncreaseBook book.copy(
                    trackers = book.trackers + (range to reset)
                )
            }

            val nextRev = book.nextRevision
            val updated = if (existing.acknowledged || existing.previousSummary == null) {
                existing.copy(
                    previousSummary = existing.baselineSummary,
                    previousAppRevenues = existing.baselineAppRevenues,
                    baselineSummary = summary,
                    baselineAppRevenues = appMap,
                    revision = nextRev,
                    acknowledged = false,
                    customStart = customStart,
                    customEnd = customEnd
                )
            } else {
                // Keep accumulating against the last value the user actually saw in the foreground UI.
                existing.copy(
                    baselineSummary = summary,
                    baselineAppRevenues = appMap,
                    revision = nextRev,
                    acknowledged = false,
                    customStart = customStart,
                    customEnd = customEnd
                )
            }
            book.copy(
                trackers = book.trackers + (range to updated),
                nextRevision = nextRev + 1L
            )
        }
    }

    /** Marks the currently displayed [range] metrics as seen by the foreground UI and persists TODAY's baseline. */
    fun markIncreaseBaselineSeen(
        range: TimeRange,
        displayedSummary: AccountSummary,
        displayedApps: List<AppMonetization>
    ) {
        if (!_session.value.isLoggedIn) return
        if (range != _selectedTimeRange.value || range != computedSummaryRange) return
        if (range == TimeRange.TODAY && !hasRecomputedFromRows && !isSummaryFromToday()) {
            return
        }

        val appMap = displayedApps.associate { it.id to it.todayRevenue }
        mutateIncreaseBook { book ->
            val existing = book.trackers[range]
            if (existing == null) {
                val initial = RangeIncreaseState(
                    baselineSummary = displayedSummary,
                    baselineAppRevenues = appMap,
                    acknowledged = true,
                    customStart = if (range == TimeRange.CUSTOM) customStartDate else null,
                    customEnd = if (range == TimeRange.CUSTOM) customEndDate else null
                )
                return@mutateIncreaseBook book.copy(trackers = book.trackers + (range to initial))
            }
            if (!metricsDiffer(existing.baselineSummary, displayedSummary) && existing.baselineAppRevenues == appMap) {
                if (existing.acknowledged) return@mutateIncreaseBook book
                book.copy(trackers = book.trackers + (range to existing.copy(acknowledged = true)))
            } else {
                book
            }
        }

        if (range == TimeRange.TODAY) {
            val todayStr = accountToday().toString()
            val appsKey = appMap.entries.sortedBy { it.key }.joinToString(",") { "${it.key}:${it.value}" }
            val sig = "$todayStr|${displayedSummary.todayRevenue}|${displayedSummary.ecpm}|${displayedSummary.impressions}|${displayedSummary.ctr}|${displayedSummary.clicks}|${displayedSummary.currencyCode}|$appsKey"
            if (sig != lastPersistedSeenKey) {
                lastPersistedSeenKey = sig
                try {
                    settings?.putString(KEY_LAST_SEEN_TODAY_DATE, todayStr)
                    settings?.putString(KEY_LAST_SEEN_TODAY_SUMMARY, json.encodeToString(displayedSummary))
                    settings?.putString(KEY_LAST_SEEN_TODAY_APPS, json.encodeToString(appMap))
                } catch (_: Exception) {}
            }
        }

        // Schedule auto-dismiss in repository scope so navigating away from Home doesn't reset the timer.
        val activeTracker = _increaseBook.value.trackers[range]
        if (activeTracker != null && activeTracker.revision > 0L && activeTracker.revision > activeTracker.dismissedRevision) {
            val rev = activeTracker.revision
            if (autoDismissJobs[range]?.first != rev) {
                autoDismissJobs[range]?.second?.cancel()
                val job = scope.launch {
                    delay(12_800L)
                    dismissIncreaseChips(range, rev)
                }
                autoDismissJobs[range] = rev to job
            }
        }
    }

    /** Hides the temporary IncreaseChip pills once their display duration finishes while keeping [previousSummary] for info dialogs. */
    fun dismissIncreaseChips(range: TimeRange, revision: Long) {
        if (revision <= 0L) return
        mutateIncreaseBook { book ->
            val existing = book.trackers[range] ?: return@mutateIncreaseBook book
            if (existing.revision != revision || existing.dismissedRevision >= revision) {
                return@mutateIncreaseBook book
            }
            book.copy(trackers = book.trackers + (range to existing.copy(dismissedRevision = revision)))
        }
    }

    /** Test helper: applies report rows directly through the production recomputation + cache pipeline. */
    internal fun applyReportRowsForTest(
        rows: List<AdMobReportRow>,
        registeredApps: List<AppMonetization> = emptyList(),
        persist: Boolean = true,
        nowMs: Long = Clock.System.now().toEpochMilliseconds()
    ) {
        cachedReportRows = rows
        if (registeredApps.isNotEmpty()) cachedRegisteredApps = registeredApps
        _reportRows.value = rows
        _lastRefreshTimestampMs.value = nowMs
        recomputeSummaryNow(persist = persist)
        if (persist) {
            settings?.putLong(KEY_CACHE_TIMESTAMP, nowMs)
        }
    }

    fun recordRefreshTimestamp() {
        _lastRefreshTimestampMs.value = Clock.System.now().toEpochMilliseconds()
    }

    fun setThemeMode(mode: ThemeMode) {
        _themeMode.value = mode
        settings?.putString(KEY_THEME_MODE, mode.name)
        tracker.trackThemeChanged(mode.name)
    }

    fun setReportPreferences(prefs: ReportPreferences) {
        if (_reportPreferences.value == prefs) return
        _reportPreferences.value = prefs
        try {
            settings?.putString(KEY_REPORT_PREFERENCES, json.encodeToString(prefs))
        } catch (_: Exception) {}
    }

    fun updateAvatarUrl(avatarUrl: String) {
        val cleanUrl = avatarUrl.trim()
        if (cleanUrl.isNotBlank() && _session.value.avatarUrl != cleanUrl) {
            _session.value = _session.value.copy(avatarUrl = cleanUrl)
            settings?.putString(KEY_USER_AVATAR_URL, cleanUrl)
        }
    }

    fun loginWithOAuthToken(name: String, email: String, token: String, avatarUrl: String? = null) {
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) {
            val err = "OAuth authorization failed: Empty token received."
            _authError.value = err
            tracker.trackLoginFailed("Google OAuth", err)
            return
        }

        tracker.trackLoginInitiated("Google OAuth")
        val gen = sessionGeneration
        refreshJob?.cancel()
        _isRefreshing.value = true
        _authError.value = null
        currentAccessToken = cleanToken

        val resolvedName = name.ifBlank { "AdMob Publisher" }
        val resolvedEmail = email.ifBlank { "" }
        val resolvedAvatar = avatarUrl ?: _session.value.avatarUrl

        _session.value = UserSession(
            isLoggedIn = true,
            userName = resolvedName,
            email = resolvedEmail,
            publisherId = if (activePublisherId.isNotBlank()) activePublisherId else "Connecting AdMob...",
            avatarUrl = resolvedAvatar
        )

        resolvedAvatar?.let { settings?.putString(KEY_USER_AVATAR_URL, it) }

        refreshJob = scope.launch {
            try {
                val ok = fetchAndApplyRealData(cleanToken, resolvedName, resolvedEmail, resolvedAvatar, isLogin = true)
                if (!ok && gen == sessionGeneration && activePublisherId.isBlank()) {
                    _session.value = UserSession(isLoggedIn = false, userName = "", email = "", publisherId = "", avatarUrl = null)
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (gen == sessionGeneration) {
                    val err = "AdMob API Error: ${e.message}"
                    _authError.value = err
                    tracker.trackLoginFailed("Google OAuth", err)
                    if (activePublisherId.isBlank()) {
                        _session.value = UserSession(isLoggedIn = false, userName = "", email = "", publisherId = "", avatarUrl = null)
                    }
                }
            } finally {
                if (gen == sessionGeneration) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    fun loginWithGoogleProfile(name: String, email: String, idToken: String? = null, avatarUrl: String? = null) {
        if (name.isBlank() && email.isBlank()) {
            val err = "Authentication cancelled or invalid Google account profile."
            _authError.value = err
            tracker.trackLoginFailed("Google Profile", err)
            return
        }

        tracker.trackLoginInitiated("Google Profile")
        val gen = sessionGeneration
        refreshJob?.cancel()
        _isRefreshing.value = true
        _authError.value = null
        currentAccessToken = idToken

        val resolvedName = name.ifBlank { "AdMob Publisher" }
        val resolvedEmail = email.ifBlank { "" }
        val resolvedAvatar = avatarUrl ?: _session.value.avatarUrl

        _session.value = UserSession(
            isLoggedIn = true,
            userName = resolvedName,
            email = resolvedEmail,
            publisherId = if (activePublisherId.isNotBlank()) activePublisherId else "Connecting...",
            avatarUrl = resolvedAvatar
        )

        settings?.apply {
            if (!idToken.isNullOrBlank()) {
                putBoolean(KEY_IS_LOGGED_IN, true)
                putString(KEY_ACCESS_TOKEN, idToken)
            }
            putString(KEY_USER_NAME, resolvedName)
            putString(KEY_USER_EMAIL, resolvedEmail)
            resolvedAvatar?.let { putString(KEY_USER_AVATAR_URL, it) }
        }

        if (!idToken.isNullOrBlank()) {
            refreshJob = scope.launch {
                try {
                    fetchAndApplyRealData(idToken, fallbackAvatarUrl = resolvedAvatar, isLogin = true)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (gen == sessionGeneration) {
                        val err = "Connection error: ${e.message ?: "Authentication failed"}"
                        _authError.value = err
                        tracker.trackLoginFailed("Google Profile", err)
                    }
                } finally {
                    if (gen == sessionGeneration) {
                        _isRefreshing.value = false
                    }
                }
            }
        } else {
            _isRefreshing.value = false
        }
    }

    fun loginWithApiToken(token: String) {
        val cleanToken = token.trim()
        if (cleanToken.isBlank()) {
            val err = "Please enter a valid Google OAuth or API token."
            _authError.value = err
            tracker.trackLoginFailed("API Token", err)
            return
        }

        tracker.trackLoginInitiated("API Token")
        val gen = sessionGeneration
        refreshJob?.cancel()
        _isRefreshing.value = true
        _authError.value = null

        refreshJob = scope.launch {
            try {
                currentAccessToken = cleanToken
                fetchAndApplyRealData(cleanToken, "AdMob Developer", "", isLogin = true)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (gen == sessionGeneration) {
                    currentAccessToken = null
                    val err = "Authentication failed: ${e.message ?: "Network error"}"
                    _authError.value = err
                    tracker.trackLoginFailed("API Token", err)
                }
            } finally {
                if (gen == sessionGeneration) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    private fun saveToOfflineCache(payload: RealAdMobPayload, token: String) {
        settings?.apply {
            putBoolean(KEY_IS_LOGGED_IN, true)
            putString(KEY_USER_NAME, payload.session.userName)
            putString(KEY_USER_EMAIL, payload.session.email)
            putString(KEY_PUBLISHER_ID, payload.session.publisherId)
            putString(KEY_ACCESS_TOKEN, token)
            payload.session.avatarUrl?.let { putString(KEY_USER_AVATAR_URL, it) }

            try {
                putString(KEY_CACHE_SUMMARY, json.encodeToString(payload.accountSummary))
                putString(KEY_CACHE_ALL_APPS, json.encodeToString(payload.apps))
                putString(KEY_CACHE_ANALYTICS, json.encodeToString(payload.analytics))
                putString(KEY_CACHE_WALLET, json.encodeToString(payload.wallet))
                // The report-rows blob can be several MB: only re-encode + rewrite it when the content changed.
                val rowsHash = payload.reportRows.hashCode()
                if (rowsHash != getInt(KEY_CACHE_ROWS_HASH, 0) || !hasLarge(KEY_CACHE_REPORT_ROWS)) {
                    if (storeLarge(KEY_CACHE_REPORT_ROWS, json.encodeToString(payload.reportRows))) {
                        putInt(KEY_CACHE_ROWS_HASH, rowsHash)
                    }
                }
                val appsHash = payload.registeredApps.hashCode()
                if (appsHash != getInt(KEY_CACHE_REG_APPS_HASH, 0) || !hasLarge(KEY_CACHE_REGISTERED_APPS)) {
                    if (storeLarge(KEY_CACHE_REGISTERED_APPS, json.encodeToString(payload.registeredApps))) {
                        putInt(KEY_CACHE_REG_APPS_HASH, appsHash)
                    }
                }
                putLong(KEY_CACHE_TIMESTAMP, Clock.System.now().toEpochMilliseconds())
            } catch (_: Exception) {
            }
        }
    }

    private fun isNetworkFailure(e: Throwable?): Boolean {
        if (e == null) return false
        val msg = (e.message ?: "").lowercase()
        val name = e::class.simpleName?.lowercase() ?: ""
        return msg.contains("network") ||
               msg.contains("timeout") ||
               msg.contains("connect") ||
               msg.contains("unreachable") ||
               msg.contains("offline") ||
               msg.contains("failed to connect") ||
               msg.contains("resolve host") ||
               msg.contains("unknownhost") ||
               msg.contains("socket") ||
               name.contains("socket") ||
               name.contains("connect") ||
               name.contains("host") ||
               name.contains("ioexception")
    }

    private fun isAuthExpiredError(msg: String): Boolean {
        val lower = msg.lowercase()
        return lower.contains("401") ||
               lower.contains("unauthorized") ||
               lower.contains("invalid authentication credentials") ||
               lower.contains("auth_token_stale") ||
               lower.contains("token expired") ||
               lower.contains("invalid_token") ||
               lower.contains("expected oauth 2 access token")
    }

    /** Serialises every network fetch so responses are applied strictly in order (no stale overwrite). */

    private suspend fun fetchAndApplyRealData(
        token: String,
        fallbackName: String = "",
        fallbackEmail: String = "",
        fallbackAvatarUrl: String? = null,
        isLogin: Boolean = false,
        source: String = "foreground"
    ): Boolean {
        diskCacheLoaded.await() // never let stale disk rows overwrite fresh network data
        pendingCacheClearJob?.join()
        return fetchMutex.withLock {
            fetchAndApplyLocked(token, fallbackName, fallbackEmail, fallbackAvatarUrl, isLogin, allowAuthRetry = true, source = source)
        }
    }

    /** Single-flight token refresh: concurrent 401s share one refresher call. */
    private suspend fun refreshTokenOnce(staleToken: String): String? = tokenRefreshMutex.withLock {
        val current = currentAccessToken
        if (!current.isNullOrBlank() && current != staleToken) return@withLock current // someone already refreshed
        val fresh = try { tokenRefresher?.invoke() } catch (_: Exception) { null }
        if (!fresh.isNullOrBlank() && fresh != staleToken) updateAccessToken(fresh)
        fresh
    }

    private suspend fun fetchAndApplyLocked(
        token: String,
        fallbackName: String,
        fallbackEmail: String,
        fallbackAvatarUrl: String?,
        isLogin: Boolean,
        allowAuthRetry: Boolean,
        source: String = "foreground"
    ): Boolean {
        val resolvedName = fallbackName.ifBlank { _session.value.userName }
        val resolvedEmail = fallbackEmail.ifBlank { _session.value.email }
        val resolvedAvatar = fallbackAvatarUrl ?: _session.value.avatarUrl
        val generation = sessionGeneration
        val realResult = apiClient.fetchRealAdMobData(
            accessToken = token,
            fallbackName = resolvedName,
            fallbackEmail = resolvedEmail,
            fallbackAvatarUrl = resolvedAvatar,
            customDailyGoal = _customDailyGoal.value
        )
        if (generation != sessionGeneration) return false // user logged out while this request was in flight
        if (realResult.isSuccess) {
            val payload = realResult.getOrThrow()
            if (payload.reportingTimeZone.isNotBlank()) {
                reportingTimeZoneId = payload.reportingTimeZone
                settings?.putString(KEY_REPORTING_TZ, payload.reportingTimeZone)
            }
            cachedReportRows = payload.reportRows
            if (_reportRows.value != payload.reportRows) _reportRows.value = payload.reportRows
            cachedRegisteredApps = payload.registeredApps
            activePublisherId = payload.primaryPublisherId

            _session.value = payload.session
            _wallet.value = payload.wallet
            _isOffline.value = false
            _lastRefreshTimestampMs.value = Clock.System.now().toEpochMilliseconds()
            runCatching { onSyncResult?.invoke(true) }

            if (isLogin) tracker.trackLoginSucceeded(
                method = if (token.startsWith("ya29")) "Google OAuth" else "API Token",
                userId = payload.session.email.ifBlank { payload.primaryPublisherId },
                email = payload.session.email,
                publisherId = payload.primaryPublisherId,
                userName = payload.session.userName,
                avatarUrl = payload.session.avatarUrl
            )

            // Recompute active summary, apps breakdown, and analytics to preserve user's selected ranges!
            recomputeJob?.cancelAndJoin()
            recomputeMutex.withLock { recomputeSummaryNow(persist = true) }

            val latestSummary = _accountSummary.value
            val topApp = _allApps.value.maxByOrNull { it.todayRevenue }?.name
            // Only report a revenue snapshot when the numbers actually moved
            val signature = "${latestSummary.todayRevenue}|${latestSummary.impressions}|${latestSummary.clicks}|${_allApps.value.size}"
            if (signature != lastSnapshotSignature) {
            lastSnapshotSignature = signature
            tracker.trackRevenueSnapshot(
                todayRevenue = latestSummary.todayRevenue,
                yesterdayRevenue = latestSummary.yesterdayRevenue,
                dailyGoal = latestSummary.dailyGoal,
                dailyGoalProgress = latestSummary.dailyGoalProgress,
                deltaAmount = latestSummary.deltaAmount,
                deltaPercentage = latestSummary.deltaPercentage,
                ecpm = latestSummary.ecpm,
                impressions = latestSummary.impressions,
                clicks = latestSummary.clicks,
                currency = latestSummary.currencyCode.ifBlank { "USD" },
                appsCount = _allApps.value.size,
                topEarningAppName = topApp
            )
            }

            saveToOfflineCache(payload, token)
            hourlyLogMutex.withLock { recordHourlyLog(success = true, source = source) }
            return true
        } else {
            val ex = realResult.exceptionOrNull()
            val err = ex?.message ?: "AdMob API request failed"

            // If token expired, try refreshing silently via tokenRefresher before reporting failure
            if (allowAuthRetry && isAuthExpiredError(err) && tokenRefresher != null) {
                val freshToken = refreshTokenOnce(token)
                if (!freshToken.isNullOrBlank() && freshToken != token) {
                    // Exactly one retry; a second 401 falls through to the error path below
                    return fetchAndApplyLocked(freshToken, fallbackName, fallbackEmail, fallbackAvatarUrl, isLogin, allowAuthRetry = false, source = source)
                }
            }

            if (isLogin) {
                tracker.trackLoginFailed(
                    method = if (token.startsWith("ya29")) "Google OAuth" else "API Token",
                    errorMessage = err
                )
            }

            if (hasOfflineCache && isNetworkFailure(ex)) {
                _isOffline.value = true
                _authError.value = null
            } else {
                _authError.value = err
            }
            hourlyLogMutex.withLock { recordHourlyLog(success = false, source = source) }
            runCatching { onSyncResult?.invoke(false) }
            return false
        }
    }

    fun refreshRealData() {
        val token = currentAccessToken
        if (token.isNullOrBlank()) {
            _authError.value = "No active OAuth session. Please tap Sign In."
            return
        }
        if (refreshJob?.isActive == true) return // single-flight: a refresh is already running
        val currentSummary = _todaySummary.value
        tracker.trackRefreshTriggered(
            tab = "Dashboard",
            triggerMethod = "Manual / Live Sync",
            isOffline = _isOffline.value,
            todayRevenue = currentSummary.todayRevenue,
            yesterdayRevenue = currentSummary.yesterdayRevenue,
            dailyGoal = currentSummary.dailyGoal,
            dailyGoalProgress = currentSummary.dailyGoalProgress,
            deltaAmount = currentSummary.deltaAmount,
            deltaPercentage = currentSummary.deltaPercentage,
            ecpm = currentSummary.ecpm,
            impressions = currentSummary.impressions,
            clicks = currentSummary.clicks,
            currency = currentSummary.currencyCode.ifBlank { "USD" },
            appsCount = _allApps.value.size,
            topEarningAppName = _allApps.value.maxByOrNull { it.todayRevenue }?.name
        )
        val gen = sessionGeneration
        _isRefreshing.value = true
        _authError.value = null
        refreshJob = scope.launch {
            try {
                fetchAndApplyRealData(token, _session.value.userName, _session.value.email, _session.value.avatarUrl)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (gen == sessionGeneration) {
                    runCatching { onSyncResult?.invoke(false) }
                    if (hasOfflineCache && isNetworkFailure(e)) {
                        _isOffline.value = true
                        _authError.value = null
                        recomputeSummary()
                    } else {
                        _authError.value = "Refresh error: ${e.message}"
                    }
                }
            } finally {
                if (gen == sessionGeneration) {
                    _isRefreshing.value = false
                }
            }
        }
    }

    /**
     * Suspends until a fresh AdMob fetch completes (for background workers / widgets).
     * Returns true if new data was fetched and applied.
     */
    suspend fun refreshForBackground(source: String = "background"): Boolean {
        val token = currentAccessToken?.takeIf { it.isNotBlank() }
            ?: refreshTokenOnce("")
        if (token.isNullOrBlank()) {
            hourlyLogMutex.withLock { recordHourlyLog(success = false, source = source) }
            return false
        }
        return try {
            val ok = fetchAndApplyRealData(token, _session.value.userName, _session.value.email, _session.value.avatarUrl, source = source)
            runCatching { kotlinx.coroutines.withTimeoutOrNull(5_000L) { tracker.flushAndWait() } }
            ok
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            hourlyLogMutex.withLock { recordHourlyLog(success = false, source = source) }
            false
        }
    }

    fun logout() {
        val prevUser = _session.value.email.ifBlank { _session.value.publisherId }
        if (prevUser.isNotBlank()) {
            tracker.trackUserLoggedOut(prevUser)
        } else {
            tracker.reset()
        }

        sessionGeneration++
        refreshJob?.cancel()
        recomputeJob?.cancel()
        _isRefreshing.value = false
        lastSnapshotSignature = null
        pendingCacheClearJob = scope.launch { apiClient.clearCaches() }
        currentAccessToken = null
        reportingTimeZoneId = null
        cachedReportRows = emptyList()
        _reportRows.value = emptyList()
        cachedRegisteredApps = emptyList()
        activePublisherId = ""

        settings?.apply {
            putBoolean(KEY_IS_LOGGED_IN, false)
            remove(KEY_USER_NAME)
            remove(KEY_USER_EMAIL)
            remove(KEY_PUBLISHER_ID)
            remove(KEY_ACCESS_TOKEN)
            remove(KEY_USER_AVATAR_URL)
            remove(KEY_CACHE_SUMMARY)
            remove(KEY_CACHE_TODAY_SUMMARY)
            remove(KEY_CACHE_ALL_APPS)
            remove(KEY_CACHE_ANALYTICS)
            remove(KEY_CACHE_WALLET)
            remove(KEY_CACHE_REPORT_ROWS)
            remove(KEY_CACHE_ROWS_HASH)
            remove(KEY_CACHE_REG_APPS_HASH)
            remove(KEY_CACHE_REGISTERED_APPS)
            remove(KEY_CACHE_TIMESTAMP)
            cacheFiles?.delete(KEY_CACHE_REPORT_ROWS)
            cacheFiles?.delete(KEY_CACHE_REGISTERED_APPS)
            remove(KEY_CUSTOM_DAILY_GOAL)
            remove(KEY_REFRESH_TOKEN)
            remove(KEY_REPORTING_TZ)
            remove(KEY_REPORT_PREFERENCES)
            remove(KEY_HOURLY_LOGS)
            remove(KEY_HIDDEN_APP_IDS)
            remove(KEY_LAST_SEEN_TODAY_DATE)
            remove(KEY_LAST_SEEN_TODAY_SUMMARY)
            remove(KEY_LAST_SEEN_TODAY_APPS)
        }
        lastPersistedSeenKey = null
        computedSummaryRange = TimeRange.TODAY
        hasRecomputedFromRows = false
        autoDismissJobs.values.forEach { it.second.cancel() }
        autoDismissJobs.clear()
        _increaseBook.value = IncreaseBook()
        _metricIncrease.value = MetricIncreaseSnapshot()
        _hiddenAppIds.value = emptySet()
        _hourlyLogs.value = emptyList()
        _customDailyGoal.value = null
        _lastRefreshTimestampMs.value = 0L // next account must not inherit the old "last synced"
        _isOffline.value = false
        _reportPreferences.value = ReportPreferences()
        _session.value = UserSession(
            isLoggedIn = false,
            userName = "",
            email = "",
            publisherId = "",
            avatarUrl = null
        )
        _accountSummary.value = createEmptySummary()
        _todaySummary.value = createEmptySummary()
        onTodaySummaryUpdated?.invoke(_todaySummary.value, _session.value)
        _allApps.value = emptyList()
        _analytics.value = createEmptyAnalytics()
        _wallet.value = createEmptyWallet()
        _authError.value = null
        _isOffline.value = false
    }


    fun setTimeRange(
        range: TimeRange,
        customStart: kotlinx.datetime.LocalDate? = null,
        customEnd: kotlinx.datetime.LocalDate? = null
    ) {
        val prevRange = _selectedTimeRange.value.name
        _selectedTimeRange.value = range
        if (range == TimeRange.CUSTOM) {
            if (customStart != null) customStartDate = customStart
            if (customEnd != null) customEndDate = customEnd
            if (customStart != null && customEnd != null) {
                tracker.trackCustomDateRangeApplied(customStart.toString(), customEnd.toString())
            }
        }
        mutateIncreaseBook { book ->
            val updatedTrackers = if (range == TimeRange.CUSTOM) {
                val existingCustom = book.trackers[TimeRange.CUSTOM]
                if (existingCustom != null && (existingCustom.customStart != customStartDate || existingCustom.customEnd != customEndDate)) {
                    book.trackers - TimeRange.CUSTOM
                } else {
                    book.trackers
                }
            } else {
                book.trackers
            }
            book.copy(activeRange = range, trackers = updatedTrackers)
        }
        tracker.trackTimeRangeChanged("Today Dashboard", range.name, prevRange)
        recomputeSummary()
    }

    fun setAnalyticsRange(range: AnalyticsRange) {
        val prevRange = _selectedAnalyticsRange.value.name
        _selectedAnalyticsRange.value = range
        tracker.trackTimeRangeChanged("Analytics Screen", range.name, prevRange)
        recomputeSummary()
    }

    fun addApp(name: String, platform: String) {
        val cleanName = name.trim()
        if (cleanName.isBlank()) return

        tracker.trackAppRegistered(cleanName, platform)

        val newApp = AppMonetization(
            id = "app-local-${_allApps.value.size + 1}",
            name = cleanName,
            category = "Mobile App",
            platform = platform,
            todayRevenue = 0.0,
            deltaVsYesterday = 0.0,
            totalImpressions = 0,
            fillRate = 0.0,
            avgEcpm = 0.0,
            formats = emptyList()
        )
        val updated = _allApps.value + newApp
        _allApps.value = updated
        try {
            settings?.putString(KEY_CACHE_ALL_APPS, json.encodeToString(updated))
        } catch (_: Exception) {}
    }

    private fun createEmptySummary(): AccountSummary {
        val isCustom = _customDailyGoal.value != null && _customDailyGoal.value!! > 0.0
        val baseDaily = if (isCustom) _customDailyGoal.value!! else 100.0
        val range = _selectedTimeRange.value
        val periodDays = when (range) {
            TimeRange.TODAY, TimeRange.YESTERDAY -> 1
            TimeRange.LAST_7_DAYS -> 7
            TimeRange.THIS_MONTH -> 30
            TimeRange.DAYS_30 -> 30
            TimeRange.CUSTOM -> 30
        }
        val periodGoal = baseDaily * periodDays
        return AccountSummary(
            todayRevenue = 0.0,
            yesterdayRevenue = 0.0,
            deltaAmount = 0.0,
            deltaPercentage = 0.0,
            dailyGoal = baseDaily,
            periodGoal = periodGoal,
            periodDays = periodDays,
            dailyGoalProgress = 0f,
            ecpm = 0.0,
            impressions = 0,
            fillRate = 0.0,
            lastSyncTime = "Syncing...",
            isCustomGoal = isCustom
        )
    }

    private fun createEmptyAnalytics(): AnalyticsSummary {
        return AnalyticsSummary(
            periodLabel = "Past 7 Days",
            totalRevenue = 0.0,
            deltaPercent = 0.0,
            avgEcpm = 0.0,
            totalImpressions = 0,
            trendPoints = emptyList(),
            territories = emptyList()
        )
    }

    private fun createEmptyWallet(): WalletSummary {
        return WalletSummary(
            unpaidBalance = 0.0,
            thresholdAmount = 100.00,
            thresholdPercent = 0f,
            nextDisbursementDate = "21st of next month",
            daysRemaining = 0,
            bankAccountTitle = "Google AdSense Payout",
            bankAccountMasked = "Awaiting Setup",
            isBankVerified = false,
            adServingStatus = "Ready to Monetize",
            policyIssuesCount = 0,
            pastPayouts = emptyList()
        )
    }
}
