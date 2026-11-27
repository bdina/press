package press.backend.metrics

import com.scalarometer.statistics.{
  AggregateCounter,
  Counter,
  Gauge,
  Histogram,
  MetricScope,
  MetricsFormat,
  PeriodicReporter,
  Registry
}
import com.zaxxer.hikari.HikariDataSource
import org.slf4j.LoggerFactory
import press.backend.config.MetricsConfig

import java.time.Duration
import java.util.concurrent.atomic.{AtomicBoolean, AtomicInteger, AtomicLong}
import javax.sql.DataSource

enum FeedRefreshOutcome:
  case NotModified, UnchangedHash, Updated, FetchFailed, ParseFailed, DbFailed

trait CacheMetricsHooks:
  def recordHit(): Unit
  def recordMiss(): Unit
  def recordEviction(): Unit
  def recordTtlExpired(): Unit

object CacheMetricsHooks:
  val Noop: CacheMetricsHooks = new CacheMetricsHooks:
    def recordHit(): Unit = ()
    def recordMiss(): Unit = ()
    def recordEviction(): Unit = ()
    def recordTtlExpired(): Unit = ()

final class CacheCounters(
  val hits: Counter,
  val misses: Counter,
  val evictions: Counter,
  val ttlExpired: Counter
) extends CacheMetricsHooks:
  override def recordHit(): Unit =
    val _ = hits.increment()

  override def recordMiss(): Unit =
    val _ = misses.increment()

  override def recordEviction(): Unit =
    val _ = evictions.increment()

  override def recordTtlExpired(): Unit =
    val _ = ttlExpired.increment()

final class PressMetrics(val config: MetricsConfig = MetricsConfig.default):
  private val metricsLog = LoggerFactory.getLogger("press.backend.metrics")
  val registry: Registry = Registry()

  private val startedAtMs: Long = System.currentTimeMillis()
  private val activityEpoch = new AtomicLong(0L)
  private val httpInflightCount = new AtomicInteger(0)
  private val jmxRegistered = new AtomicBoolean(false)

  // Fixed lifetime HTTP & Auth counters
  val httpRequestsTotal: Counter = Counter("http.requests.total")
  val httpRequests2xx: Counter = Counter("http.requests.2xx")
  val httpRequests3xx: Counter = Counter("http.requests.3xx")
  val httpRequests4xx: Counter = Counter("http.requests.4xx")
  val httpRequests5xx: Counter = Counter("http.requests.5xx")
  val httpRequestsErrors: Counter = Counter("http.requests.errors")
  val httpHealthcheckRequests: Counter = Counter("http.healthcheck.requests")
  val httpGreaderRequests: Counter = Counter("http.greader.requests")
  val authSuccessBasic: Counter = Counter("auth.success.basic")
  val authSuccessApiKey: Counter = Counter("auth.success.api_key")
  val authFailure: Counter = Counter("auth.failure")
  val greaderAuthSuccess: Counter = Counter("greader.auth.success")
  val greaderAuthFailure: Counter = Counter("greader.auth.failure")
  val greaderLoginSuccess: Counter = Counter("greader.login.success")
  val greaderLoginFailure: Counter = Counter("greader.login.failure")

  // Fixed lifetime feed refresh counters
  val refreshTicksTotal: Counter = Counter("refresh.ticks.total")
  val refreshTicksOverlapSkipped: Counter = Counter("refresh.ticks.overlap_skipped")
  val refreshFeedsOk: Counter = Counter("refresh.feeds.ok")
  val refreshFeedsNotModified: Counter = Counter("refresh.feeds.not_modified")
  val refreshFeedsUnchangedHash: Counter = Counter("refresh.feeds.unchanged_hash")
  val refreshFeedsUpdated: Counter = Counter("refresh.feeds.updated")
  val refreshFeedsFetchFailed: Counter = Counter("refresh.feeds.fetch_failed")
  val refreshFeedsParseFailed: Counter = Counter("refresh.feeds.parse_failed")
  val refreshFeedsDbFailed: Counter = Counter("refresh.feeds.db_failed")
  val refreshEntriesInserted: Counter = Counter("refresh.entries.inserted")
  val refreshEntriesUpdated: Counter = Counter("refresh.entries.updated")
  val refreshEntriesUpserted: Counter = Counter("refresh.entries.upserted")

  // Fixed lifetime SSE realtime counters
  val sseEventsPublished: Counter = Counter("sse.events.published")
  val sseEventsDropped: Counter = Counter("sse.events.dropped")

  // Per-cache fixed lifetime counters
  val cacheEntryContent: CacheCounters = registerCacheCounters("entry_content")
  val cacheEntryGuid: CacheCounters = registerCacheCounters("entry_guid")
  val cacheFeedHttpState: CacheCounters = registerCacheCounters("feed_http_state")
  val cacheUserSettings: CacheCounters = registerCacheCounters("user_settings")
  val cacheCategoryTree: CacheCounters = registerCacheCounters("category_tree")
  val cacheUnreadStats: CacheCounters = registerCacheCounters("unread_stats")
  val cacheAuthBasic: CacheCounters = registerCacheCounters("auth_basic")
  val cacheAuthApiKey: CacheCounters = registerCacheCounters("auth_api_key")

  // Resettable interval distributions (bounded snapshots + O(1) aggregates)
  val httpLatencyMs: Histogram = Histogram("http.latency.ms", max_snapshots = config.histogramMaxSnapshots)
  val refreshTickDurationMs: Histogram =
    Histogram("refresh.tick.duration.ms", max_snapshots = config.histogramMaxSnapshots)
  val refreshFeedDurationMs: Histogram =
    Histogram("refresh.feed.duration.ms", max_snapshots = config.histogramMaxSnapshots)
  val refreshTicksDue: AggregateCounter = AggregateCounter("refresh.ticks.due")
  val refreshFeedBytes: AggregateCounter = AggregateCounter("refresh.feed.bytes")

  private def registerCacheCounters(cacheName: String): CacheCounters =
    val cc = new CacheCounters(
      hits = Counter(s"cache.$cacheName.hits"),
      misses = Counter(s"cache.$cacheName.misses"),
      evictions = Counter(s"cache.$cacheName.evictions"),
      ttlExpired = Counter(s"cache.$cacheName.ttl_expired")
    )
    val _ = registry.registerFixedCounter(cc.hits)
    val _ = registry.registerFixedCounter(cc.misses)
    val _ = registry.registerFixedCounter(cc.evictions)
    val _ = registry.registerFixedCounter(cc.ttlExpired)
    cc

  private val fixedCounters: List[Counter] = List(
    httpRequestsTotal,
    httpRequests2xx,
    httpRequests3xx,
    httpRequests4xx,
    httpRequests5xx,
    httpRequestsErrors,
    httpHealthcheckRequests,
    httpGreaderRequests,
    authSuccessBasic,
    authSuccessApiKey,
    authFailure,
    greaderAuthSuccess,
    greaderAuthFailure,
    greaderLoginSuccess,
    greaderLoginFailure,
    refreshTicksTotal,
    refreshTicksOverlapSkipped,
    refreshFeedsOk,
    refreshFeedsNotModified,
    refreshFeedsUnchangedHash,
    refreshFeedsUpdated,
    refreshFeedsFetchFailed,
    refreshFeedsParseFailed,
    refreshFeedsDbFailed,
    refreshEntriesInserted,
    refreshEntriesUpdated,
    refreshEntriesUpserted,
    sseEventsPublished,
    sseEventsDropped
  )

  fixedCounters.foreach: c =>
    val _ = registry.registerFixedCounter(c)

  val _ = registry.registerFixedMetric(Gauge.int("http.inflight")(httpInflightCount.get()))
  val _ = (registry ++= List(
    httpLatencyMs,
    refreshTickDurationMs,
    refreshFeedDurationMs,
    refreshTicksDue,
    refreshFeedBytes
  ))

  private inline def inc(c: Counter): Unit =
    val _ = c.increment()

  private inline def incBy(c: Counter, n: Long): Unit =
    val _ = c.increment(n)

  private inline def recordHist(h: Histogram, value: Long): Unit =
    val _ = h.incrementByAndRecordSnapshot(value)

  private inline def recordAgg(a: AggregateCounter, value: Long): Unit =
    val _ = a.increment(value)

  private def markActivity(): Unit =
    val _ = activityEpoch.incrementAndGet()

  def currentActivityEpoch: Long = activityEpoch.get()

  def recordHttpRequestStart(): Unit =
    if config.enabled then
      val _ = httpInflightCount.incrementAndGet()

  def recordHttpRequestComplete(
    status: Int,
    durationMs: Long,
    isGreader: Boolean,
    isHealthcheck: Boolean,
    isSse: Boolean
  ): Unit =
    if config.enabled then
      val _ = httpInflightCount.updateAndGet(cur => if cur > 0 then cur - 1 else 0)
      if isHealthcheck then inc(httpHealthcheckRequests)
      else
        inc(httpRequestsTotal)
        if status >= 200 && status < 300 then inc(httpRequests2xx)
        else if status >= 300 && status < 400 then inc(httpRequests3xx)
        else if status >= 400 && status < 500 then inc(httpRequests4xx)
        else if status >= 500 then inc(httpRequests5xx)
        if isGreader then inc(httpGreaderRequests)
        if !isSse && durationMs >= 0L then recordHist(httpLatencyMs, durationMs)
        markActivity()

  def recordHttpRequestFailure(durationMs: Long, isGreader: Boolean, isHealthcheck: Boolean): Unit =
    if config.enabled then
      val _ = httpInflightCount.updateAndGet(cur => if cur > 0 then cur - 1 else 0)
      if isHealthcheck then inc(httpHealthcheckRequests)
      else
        inc(httpRequestsTotal)
        inc(httpRequestsErrors)
        inc(httpRequests5xx)
        if isGreader then inc(httpGreaderRequests)
        if durationMs >= 0L then recordHist(httpLatencyMs, durationMs)
        markActivity()

  def recordAuthSuccess(method: String): Unit =
    if config.enabled then
      if method == "api_key" then inc(authSuccessApiKey)
      else inc(authSuccessBasic)
      markActivity()

  def recordAuthFailure(): Unit =
    if config.enabled then
      inc(authFailure)
      markActivity()

  def recordGReaderAuthSuccess(): Unit =
    if config.enabled then
      inc(greaderAuthSuccess)
      markActivity()

  def recordGReaderAuthFailure(): Unit =
    if config.enabled then
      inc(greaderAuthFailure)
      markActivity()

  def recordGReaderLogin(success: Boolean): Unit =
    if config.enabled then
      if success then inc(greaderLoginSuccess)
      else inc(greaderLoginFailure)
      markActivity()

  def recordRefreshTickOverlapSkipped(): Unit =
    if config.enabled then
      inc(refreshTicksOverlapSkipped)
      markActivity()

  def recordRefreshTickCompleted(
    dueCount: Int,
    durationMs: Long,
    hadActivity: Boolean = true
  ): Unit =
    if config.enabled && dueCount > 0 then
      inc(refreshTicksTotal)
      recordAgg(refreshTicksDue, dueCount.toLong)
      if durationMs >= 0L then recordHist(refreshTickDurationMs, durationMs)
      if hadActivity then markActivity()

  def recordFeedRefresh(
    outcome: FeedRefreshOutcome,
    durationMs: Long,
    bytes: Long = -1L,
    entriesUpserted: Int = 0,
    entriesInserted: Int = 0,
    entriesUpdated: Int = 0
  ): Unit =
    if config.enabled then
      outcome match
        case FeedRefreshOutcome.NotModified =>
          inc(refreshFeedsOk)
          inc(refreshFeedsNotModified)
        case FeedRefreshOutcome.UnchangedHash =>
          inc(refreshFeedsOk)
          inc(refreshFeedsUnchangedHash)
        case FeedRefreshOutcome.Updated =>
          inc(refreshFeedsOk)
          inc(refreshFeedsUpdated)
        case FeedRefreshOutcome.FetchFailed =>
          inc(refreshFeedsFetchFailed)
        case FeedRefreshOutcome.ParseFailed =>
          inc(refreshFeedsParseFailed)
        case FeedRefreshOutcome.DbFailed =>
          inc(refreshFeedsDbFailed)
      if bytes >= 0L then recordAgg(refreshFeedBytes, bytes)
      val actualChanged =
        if entriesInserted > 0 || entriesUpdated > 0 then entriesInserted + entriesUpdated
        else entriesUpserted
      if entriesInserted > 0 then incBy(refreshEntriesInserted, entriesInserted.toLong)
      if entriesUpdated > 0 then incBy(refreshEntriesUpdated, entriesUpdated.toLong)
      if actualChanged > 0 then incBy(refreshEntriesUpserted, actualChanged.toLong)
      if durationMs >= 0L then recordHist(refreshFeedDurationMs, durationMs)
      val isFailure = outcome match
        case FeedRefreshOutcome.FetchFailed | FeedRefreshOutcome.ParseFailed | FeedRefreshOutcome.DbFailed => true
        case _ => false
      if isFailure || (outcome == FeedRefreshOutcome.Updated && actualChanged > 0) then
        markActivity()

  def recordSseEvent(delivered: Boolean): Unit =
    if config.enabled then
      if delivered then inc(sseEventsPublished)
      else inc(sseEventsDropped)
      markActivity()

  def registerCacheSizeGauges(
    entryContentSize: () => Int,
    entryGuidSize: () => Int,
    feedHttpStateSize: () => Int,
    userSettingsSize: () => Int,
    categoryTreeSize: () => Int,
    authBasicSize: () => Int,
    authApiKeySize: () => Int,
    unreadStatsSize: () => Int = () => 0
  ): MetricScope =
    registry.scoped(
      Gauge.int("cache.entry_content.size")(entryContentSize()),
      Gauge.int("cache.entry_guid.size")(entryGuidSize()),
      Gauge.int("cache.feed_http_state.size")(feedHttpStateSize()),
      Gauge.int("cache.user_settings.size")(userSettingsSize()),
      Gauge.int("cache.category_tree.size")(categoryTreeSize()),
      Gauge.int("cache.unread_stats.size")(unreadStatsSize()),
      Gauge.int("cache.auth_basic.size")(authBasicSize()),
      Gauge.int("cache.auth_api_key.size")(authApiKeySize())
    )

  def registerSseGauges(
    activeSubscribers: () => Int,
    activeTokens: () => Int
  ): MetricScope =
    registry.scoped(
      Gauge.int("sse.subscribers.active")(activeSubscribers()),
      Gauge.int("sse.tokens.active")(activeTokens())
    )

  def registerDataSourceGauges(ds: DataSource): MetricScope =
    def poolBean = ds match
      case hikari: HikariDataSource => Option(hikari.getHikariPoolMXBean)
      case _ => None
    registry.scoped(
      Gauge.int("db.pool.active")(poolBean.map(_.getActiveConnections).getOrElse(0)),
      Gauge.int("db.pool.idle")(poolBean.map(_.getIdleConnections).getOrElse(0)),
      Gauge.int("db.pool.total")(poolBean.map(_.getTotalConnections).getOrElse(0)),
      Gauge.int("db.pool.waiting")(poolBean.map(_.getThreadsAwaitingConnection).getOrElse(0))
    )

  def registerRuntimeGauges(): MetricScope =
    val rt = Runtime.getRuntime
    registry.scoped(
      Gauge.long("runtime.memory.used_bytes")(rt.totalMemory() - rt.freeMemory()),
      Gauge.long("runtime.memory.total_bytes")(rt.totalMemory()),
      Gauge.long("runtime.memory.max_bytes")(rt.maxMemory()),
      Gauge.long("runtime.uptime.seconds")(math.max(0L, (System.currentTimeMillis() - startedAtMs) / 1000L))
    )

  def formatJson(reset: Boolean = false): String =
    MetricsFormat.Json.format(registry, reset = reset)

  def formatLogfmt(reset: Boolean = false): String =
    MetricsFormat.Logfmt.format(registry, reset = reset)

  def formatAdminJson(users: Long, feeds: Long, reset: Boolean = false): String =
    val sb = new java.lang.StringBuilder(512)
    val _ = sb.append("{\"users\":").append(users).append(",\"feeds\":").append(feeds).append(",\"metrics\":")
    MetricsFormat.Json.writeTo(registry, sb, reset = reset)
    val _ = sb.append('}')
    sb.toString

  def formatAdminLogfmt(users: Long, feeds: Long, reset: Boolean = false): String =
    val sb = new java.lang.StringBuilder(512)
    val _ = sb.append("users=").append(users).append(" feeds=").append(feeds)
    val beforeMetrics = sb.length()
    val _ = sb.append(' ')
    MetricsFormat.Logfmt.writeTo(registry, sb, reset = reset)
    if sb.length() == beforeMetrics + 1 then sb.setLength(beforeMetrics)
    sb.toString

  def startReporter(
    flushOnClose: Boolean = true,
    onLine: String => Unit = line => metricsLog.info(line)
  ): Option[PeriodicReporter] =
    val intervalMs = config.logInterval.toMillis
    if !config.enabled || intervalMs <= 0L then None
    else
      val fmt: MetricsFormat =
        if config.logFormat == "json" then MetricsFormat.Json
        else MetricsFormat.Logfmt
      val lastReportedEpoch = new AtomicLong(activityEpoch.get())
      val reporter = PeriodicReporter.start(
        registry = registry,
        interval = Duration.ofMillis(intervalMs),
        format = fmt,
        reset = config.logReset,
        prefix = "[press:metrics] ",
        skipWhenEmpty = true,
        flushOnClose = flushOnClose,
        threadName = "press-metrics-reporter"
      ): line =>
        val currentEpoch = activityEpoch.get()
        if currentEpoch != lastReportedEpoch.get() then
          lastReportedEpoch.set(currentEpoch)
          onLine(line)
      Some(reporter)

  def initializeJmxIfEnabled(): Boolean =
    if config.enabled && config.jmxEnabled && System.getProperty("com.sun.management.jmxremote") != null &&
      jmxRegistered.compareAndSet(false, true)
    then
      registry.initializeJmx()
      true
    else false

  def unregisterJmxIfEnabled(): Unit =
    if jmxRegistered.compareAndSet(true, false) then
      registry.unregisterJmx()

object PressMetrics:
  @volatile private var currentInstance: PressMetrics = new PressMetrics(MetricsConfig.disabled)

  def current: PressMetrics = currentInstance

  def init(config: MetricsConfig): PressMetrics =
    val next = new PressMetrics(config)
    currentInstance = next
    next

  def resetForTest(config: MetricsConfig = MetricsConfig.default): PressMetrics =
    init(config)
