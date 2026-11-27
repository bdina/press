package press.backend.metrics

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.config.MetricsConfig
import spray.json.*

import java.util.concurrent.CopyOnWriteArrayList
import scala.concurrent.duration.DurationInt

@RunWith(classOf[JUnitRunner])
final class PressMetricsSpec extends AnyFunSuite, Matchers:

  test("preserves fixed lifetime counters while resetting interval histograms and aggregates"):
    val m = new PressMetrics(MetricsConfig.default)
    m.recordHttpRequestStart()
    m.registry.stats(reset = false)("http.inflight").intValue() shouldBe 1
    m.recordHttpRequestComplete(status = 200, durationMs = 15L, isGreader = false, isHealthcheck = false, isSse = false)
    m.recordHttpRequestStart()
    m.recordHttpRequestComplete(status = 404, durationMs = 25L, isGreader = true, isHealthcheck = false, isSse = false)
    m.recordHttpRequestStart()
    m.recordHttpRequestFailure(durationMs = 50L, isGreader = false, isHealthcheck = false)
    m.recordAuthSuccess("basic")
    m.recordAuthSuccess("api_key")
    m.recordAuthFailure()
    m.recordGReaderAuthSuccess()
    m.recordGReaderAuthFailure()
    m.recordGReaderLogin(success = true)
    m.recordGReaderLogin(success = false)
    m.recordRefreshTickOverlapSkipped()
    m.recordRefreshTickCompleted(dueCount = 4, durationMs = 120L, hadActivity = true)
    m.recordFeedRefresh(FeedRefreshOutcome.Updated, durationMs = 45L, bytes = 2048L, entriesInserted = 2, entriesUpdated = 1)
    m.recordFeedRefresh(FeedRefreshOutcome.NotModified, durationMs = 10L)
    m.recordFeedRefresh(FeedRefreshOutcome.UnchangedHash, durationMs = 20L, bytes = 1024L)
    m.recordFeedRefresh(FeedRefreshOutcome.FetchFailed, durationMs = 30L)
    m.recordFeedRefresh(FeedRefreshOutcome.ParseFailed, durationMs = 12L)
    m.recordFeedRefresh(FeedRefreshOutcome.DbFailed, durationMs = 18L)
    m.recordSseEvent(delivered = true)
    m.recordSseEvent(delivered = false)
    m.cacheEntryContent.recordHit()
    m.cacheEntryContent.recordMiss()
    m.cacheEntryContent.recordEviction()
    m.cacheEntryContent.recordTtlExpired()
    m.cacheUnreadStats.recordHit()
    m.cacheUnreadStats.recordMiss()

    val snap = m.registry.stats(reset = true)
    snap("http.inflight").intValue() shouldBe 0
    snap("http.requests.total").longValue() shouldBe 3L
    snap("http.requests.2xx").longValue() shouldBe 1L
    snap("http.requests.4xx").longValue() shouldBe 1L
    snap("http.requests.5xx").longValue() shouldBe 1L
    snap("http.requests.errors").longValue() shouldBe 1L
    snap("http.greader.requests").longValue() shouldBe 1L
    snap("auth.success.basic").longValue() shouldBe 1L
    snap("auth.success.api_key").longValue() shouldBe 1L
    snap("auth.failure").longValue() shouldBe 1L
    snap("greader.auth.success").longValue() shouldBe 1L
    snap("greader.auth.failure").longValue() shouldBe 1L
    snap("greader.login.success").longValue() shouldBe 1L
    snap("greader.login.failure").longValue() shouldBe 1L
    snap("refresh.ticks.total").longValue() shouldBe 1L
    snap("refresh.ticks.overlap_skipped").longValue() shouldBe 1L
    snap("refresh.ticks.due.max").longValue() shouldBe 4L
    snap("refresh.feeds.ok").longValue() shouldBe 3L
    snap("refresh.feeds.updated").longValue() shouldBe 1L
    snap("refresh.feeds.not_modified").longValue() shouldBe 1L
    snap("refresh.feeds.unchanged_hash").longValue() shouldBe 1L
    snap("refresh.feeds.fetch_failed").longValue() shouldBe 1L
    snap("refresh.feeds.parse_failed").longValue() shouldBe 1L
    snap("refresh.feeds.db_failed").longValue() shouldBe 1L
    snap("refresh.entries.inserted").longValue() shouldBe 2L
    snap("refresh.entries.updated").longValue() shouldBe 1L
    snap("refresh.entries.upserted").longValue() shouldBe 3L
    snap("refresh.feed.bytes.min").longValue() shouldBe 1024L
    snap("refresh.feed.bytes.max").longValue() shouldBe 2048L
    snap("sse.events.published").longValue() shouldBe 1L
    snap("sse.events.dropped").longValue() shouldBe 1L
    snap("cache.entry_content.hits").longValue() shouldBe 1L
    snap("cache.entry_content.misses").longValue() shouldBe 1L
    snap("cache.entry_content.evictions").longValue() shouldBe 1L
    snap("cache.entry_content.ttl_expired").longValue() shouldBe 1L
    snap("cache.unread_stats.hits").longValue() shouldBe 1L
    snap("cache.unread_stats.misses").longValue() shouldBe 1L
    snap("http.latency.ms.0.5").doubleValue() shouldBe 25.0

    val afterReset = m.registry.stats(reset = false)
    afterReset("http.requests.total").longValue() shouldBe 3L
    afterReset("refresh.feeds.ok").longValue() shouldBe 3L
    afterReset("http.latency.ms.0.5").doubleValue() shouldBe 0.0
    afterReset("refresh.ticks.due.max").longValue() shouldBe 0L

  test("healthchecks and zero-due refresh ticks do not trigger idle-gated periodic logging"):
    val cfg = new MetricsConfig(
      enabled = true,
      logInterval = 10.minutes,
      logFormat = "logfmt",
      logReset = true,
      histogramMaxSnapshots = 64,
      jmxEnabled = false
    )
    val m = new PressMetrics(cfg)
    val lines = new CopyOnWriteArrayList[String]()
    val reporter = m.startReporter(flushOnClose = false, onLine = l => { val _ = lines.add(l) }).get
    try
      // Healthchecks, zero-due ticks, and unchanged 304/hash refreshes must NOT wake idle reporter
      m.recordHttpRequestStart()
      m.recordHttpRequestComplete(status = 200, durationMs = 2L, isGreader = false, isHealthcheck = true, isSse = false)
      m.recordRefreshTickCompleted(dueCount = 0, durationMs = 1L, hadActivity = false)
      m.recordFeedRefresh(FeedRefreshOutcome.NotModified, durationMs = 8L)
      m.recordFeedRefresh(FeedRefreshOutcome.UnchangedHash, durationMs = 14L, bytes = 512L)
      m.recordFeedRefresh(FeedRefreshOutcome.Updated, durationMs = 20L, bytes = 1024L, entriesInserted = 0, entriesUpdated = 0)
      m.recordRefreshTickCompleted(dueCount = 3, durationMs = 42L, hadActivity = false)
      val _ = reporter.reportOnce()
      lines.size() shouldBe 0
      val idleStats = m.registry.stats(reset = false)
      idleStats("http.healthcheck.requests").longValue() shouldBe 1L
      idleStats("http.requests.total").longValue() shouldBe 0L
      idleStats("refresh.ticks.total").longValue() shouldBe 1L
      idleStats("refresh.feeds.not_modified").longValue() shouldBe 1L
      idleStats("refresh.feeds.unchanged_hash").longValue() shouldBe 1L

      // Real request activity triggers a single logfmt summary, then goes idle again
      m.recordHttpRequestStart()
      m.recordHttpRequestComplete(status = 200, durationMs = 18L, isGreader = false, isHealthcheck = false, isSse = false)
      val _ = reporter.reportOnce()
      lines.size() shouldBe 1
      lines.get(0) should startWith("[press:metrics] ")
      lines.get(0) should include("http.requests.total=1")

      val _ = reporter.reportOnce()
      lines.size() shouldBe 1

      // Actual entry insert wakes reporter once
      m.recordFeedRefresh(FeedRefreshOutcome.Updated, durationMs = 25L, bytes = 1024L, entriesInserted = 1)
      val _ = reporter.reportOnce()
      lines.size() shouldBe 2
      lines.get(1) should include("refresh.entries.inserted=1")

      // Fetch failure wakes reporter once
      m.recordFeedRefresh(FeedRefreshOutcome.FetchFailed, durationMs = 30L)
      val _ = reporter.reportOnce()
      lines.size() shouldBe 3
      lines.get(2) should include("refresh.feeds.fetch_failed=1")
    finally reporter.close()

  test("formats admin JSON and Logfmt payloads while preserving top-level users and feeds"):
    val m = new PressMetrics(MetricsConfig.default)
    m.recordHttpRequestStart()
    m.recordHttpRequestComplete(status = 200, durationMs = 10L, isGreader = false, isHealthcheck = false, isSse = false)
    val scope = m.registerRuntimeGauges()
    try
      val jsonObj = m.formatAdminJson(users = 2L, feeds = 9L, reset = false).parseJson.asJsObject
      jsonObj.fields("users") shouldBe JsNumber(2)
      jsonObj.fields("feeds") shouldBe JsNumber(9)
      val metricsObj = jsonObj.fields("metrics").asJsObject
      metricsObj.fields("http.requests.total") shouldBe JsNumber(1)
      metricsObj.fields.contains("runtime.uptime.seconds") shouldBe true

      val logfmt = m.formatAdminLogfmt(users = 2L, feeds = 9L, reset = false)
      logfmt should startWith("users=2 feeds=9 ")
      logfmt should include("http.requests.total=1")
    finally scope.close()

  test("disabled metrics config produces no-op recording and no periodic reporter"):
    val m = new PressMetrics(MetricsConfig.disabled)
    m.recordHttpRequestStart()
    m.recordHttpRequestComplete(status = 200, durationMs = 10L, isGreader = false, isHealthcheck = false, isSse = false)
    m.registry.stats(reset = false)("http.requests.total").longValue() shouldBe 0L
    m.startReporter() shouldBe None
