package press.backend

import com.typesafe.config.ConfigFactory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.BasicHttpCredentials
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.concurrent.Eventually
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatest.time.Millis
import org.scalatest.time.Seconds
import org.scalatest.time.Span
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.JsonFormats.given
import press.backend.api.PressRoutes
import press.backend.api.dto.Entries
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.refresh.FeedRefreshScheduler
import press.backend.repository.jdbc.ResourceId

import java.util.UUID
import java.util.concurrent.TimeUnit
import scala.io.Source

@RunWith(classOf[JUnitRunner])
final class FeedRefreshSchedulerSpec
    extends AnyFunSuite,
      Matchers,
      ScalatestRouteTest,
      Eventually:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  override implicit val patienceConfig: PatienceConfig =
    PatienceConfig(timeout = scaled(Span(15, Seconds)), interval = scaled(Span(100, Millis)))

  private def rssFixture: String =
    val stream = getClass.getResourceAsStream("/feed/rss.xml")
    try Source.fromInputStream(stream, "UTF-8").mkString
    finally stream.close()

  private val rssWithSecondItem: String =
    """<?xml version="1.0" encoding="UTF-8"?>
      |<rss version="2.0"><channel>
      |<title>Test Feed</title><link>http://localhost/</link>
      |<item><title>Hello Item</title><link>http://localhost/item1</link>
      |<guid isPermaLink="false">item-guid-1</guid><description>Body one</description></item>
      |<item><title>Second</title><link>http://localhost/item2</link>
      |<guid isPermaLink="false">item-guid-2</guid><description>Body two</description></item>
      |</channel></rss>""".stripMargin

  private val rssTeaserOnly: String =
    """<?xml version="1.0" encoding="UTF-8"?>
      |<rss version="2.0"><channel>
      |<title>Test Feed</title><link>http://localhost/</link>
      |<item><title>Hello Item</title><link>http://localhost/item1</link>
      |<guid isPermaLink="false">item-guid-1</guid>
      |<description><![CDATA[teaser text]]></description></item>
      |</channel></rss>""".stripMargin

  private val rssUpgradedModuleContent: String =
    """<?xml version="1.0" encoding="UTF-8"?>
      |<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/"><channel>
      |<title>Test Feed</title><link>http://localhost/</link>
      |<item><title>Hello Item</title><link>http://localhost/item1</link>
      |<guid isPermaLink="false">item-guid-1</guid>
      |<description><![CDATA[teaser text]]></description>
      |<content:encoded><![CDATA[<p>full article</p><img src="https://img.example/u.jpg" />]]></content:encoded></item>
      |</channel></rss>""".stripMargin

  test("background tick picks up new RSS items after mock body swap"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    val mem = "press_refresh_sched"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 200ms
          min-interval-per-feed = 100ms
          per-host-min-interval = 50ms
          parallelism = 2
          max-backoff-exponent = 4
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/feed.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("admin", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"Sched Feed","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      server.enqueue(
        MockResponse()
          .setBody(rssWithSecondItem)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val handle = FeedRefreshScheduler.start(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
      try
        eventually:
          Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
            status shouldBe StatusCodes.OK
            responseAs[Entries].entries should have length 2
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()

  test("background tick upgrades teaser content to module full content for existing entry"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssTeaserOnly)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    val mem = "press_refresh_sched_module_upgrade"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 200ms
          min-interval-per-feed = 100ms
          per-host-min-interval = 50ms
          parallelism = 2
          max-backoff-exponent = 4
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/feed.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"admin2","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("admin2", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"Sched Feed 2","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      var eid = ""
      Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val ent = responseAs[Entries]
        ent.entries should have length 1
        eid = ent.entries.head.id
      Get(s"/rest/entry/get?id=$eid") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        responseAs[press.backend.api.dto.Entry].content.getOrElse("") should include("teaser text")

      server.enqueue(
        MockResponse()
          .setBody(rssUpgradedModuleContent)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val handle = FeedRefreshScheduler.start(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
      try
        eventually:
          Get(s"/rest/entry/get?id=$eid") ~> addCredentials(creds) ~> route ~> check:
            status shouldBe StatusCodes.OK
            val one = responseAs[press.backend.api.dto.Entry]
            one.content.getOrElse("") should include("<p>full article</p>")
            one.content.getOrElse("") should include("""<img src="https://img.example/u.jpg" />""")
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()

  test("overlapping scheduler tick is skipped while prior refresh runs"):
    FeedRefreshScheduler.overlapSkipCount.set(0)
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .setBodyDelay(400, TimeUnit.MILLISECONDS)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    val mem = "press_refresh_overlap"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 100ms
          min-interval-per-feed = 50ms
          per-host-min-interval = 20ms
          parallelism = 2
          max-backoff-exponent = 4
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/slow.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"ov","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("ov", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Slow","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val handle = FeedRefreshScheduler.start(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
      try
        Thread.sleep(350)
        FeedRefreshScheduler.overlapSkipCount.get() should be > 0
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()

  test("background tick handles HTTP 304 Not Modified and sends conditional headers"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
        .addHeader("ETag", "\"v100\"")
    )
    server.start()
    val mem = "press_refresh_sched_304"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 200ms
          min-interval-per-feed = 100ms
          per-host-min-interval = 50ms
          parallelism = 2
          max-backoff-exponent = 4
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/feed304.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"user304","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("user304", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Feed 304","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString

      // Initial subscribe request was consumed from server.takeRequest
      val subReq = server.takeRequest(1, TimeUnit.SECONDS)
      subReq should not be null

      // Enqueue 304 Not Modified for next refresh tick
      server.enqueue(
        MockResponse()
          .setResponseCode(304)
      )
      val handle = FeedRefreshScheduler.start(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
      try
        eventually:
          val recordedReq = server.takeRequest(1, TimeUnit.SECONDS)
          recordedReq should not be null
          recordedReq.getHeader("If-None-Match") shouldBe "\"v100\""
        Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
          status shouldBe StatusCodes.OK
          responseAs[Entries].entries should have length 1
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()

  test("background tick handles HTTP 200 with identical body content via body hash"):
    val server = MockWebServer()
    // Initial subscribe returns 200 without conditional headers (ETag/Last-Modified)
    server.enqueue(
      MockResponse()
        .setResponseCode(200)
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    val mem = "press_refresh_sched_body_hash"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 200ms
          min-interval-per-feed = 100ms
          per-host-min-interval = 50ms
          parallelism = 2
          max-backoff-exponent = 4
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/feed-hash.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"userhash","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("userhash", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Feed Hash","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString

      // Initial subscribe request was consumed from server.takeRequest
      val subReq = server.takeRequest(1, TimeUnit.SECONDS)
      subReq should not be null

      // Enqueue identical HTTP 200 body (no 304, no etag) for next refresh tick
      server.enqueue(
        MockResponse()
          .setResponseCode(200)
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val handle = FeedRefreshScheduler.start(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
      try
        eventually:
          val recordedReq = server.takeRequest(1, TimeUnit.SECONDS)
          recordedReq should not be null
        Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
          status shouldBe StatusCodes.OK
          responseAs[Entries].entries should have length 1
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()

  test("304 and unchanged-hash defer H2 last_refresh writes while keeping API fresh, flush on demand, and recover errors immediately"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
        .addHeader("ETag", "\"defer-v1\"")
    )
    server.start()
    val mem = "press_refresh_defer_ts"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 200ms
          min-interval-per-feed = 50ms
          per-host-min-interval = 20ms
          parallelism = 2
          max-backoff-exponent = 4
          timestamp-persist-interval = 1h
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/defer.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"deferuser","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("deferuser", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Defer Feed","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      val _ = server.takeRequest(1, TimeUnit.SECONDS)

      val (feedId, initialDbTs) = scala.util.Using.resource(ds.getConnection): c =>
        val row = press.backend.repository.jdbc.JdbcFeedRepository.listSubscribedFeeds(c).head
        (row.id, row.lastRefresh.get)

      Thread.sleep(25)
      server.enqueue(MockResponse().setResponseCode(304))
      val ok304 = press.backend.service.FeedService.refreshSingleFeed(
        ds,
        feedId,
        feedUrl,
        cfg.maxFeedFetchBytes,
        priorErrorCount = 0,
        dbLastRefresh = Some(initialDbTs),
        timestampPersistInterval = cfg.refresh.timestampPersistInterval
      )
      ok304 shouldBe true

      // DB last_refresh should NOT have been rewritten yet, while in-memory timestamp is newer and dirty
      val afterDeferDbTs = scala.util.Using.resource(ds.getConnection): c =>
        press.backend.repository.jdbc.JdbcFeedRepository.listSubscribedFeeds(c).head.lastRefresh.get
      afterDeferDbTs shouldBe initialDbTs
      press.backend.cache.PressCache.current.pendingDirtyRefreshCount shouldBe 1
      val memTs = press.backend.cache.PressCache.current.effectiveLastRefresh(feedId, Some(initialDbTs)).get
      memTs.isAfter(initialDbTs) shouldBe true

      // API exposes live in-memory lastRefresh
      Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val sub = responseAs[press.backend.api.dto.Subscription]
        sub.lastRefresh shouldBe Some(
          press.backend.repository.jdbc.JdbcFeedSubscriptionRepository.tsIso(java.sql.Timestamp.from(memTs))
        )

      // Shutdown flush persists dirty timestamp to H2 (H2 TIMESTAMP rounds to microseconds)
      val flushed = press.backend.service.FeedService.flushPendingRefreshTimestamps(ds)
      flushed shouldBe 1
      press.backend.cache.PressCache.current.pendingDirtyRefreshCount shouldBe 0
      val afterFlushDbTs = scala.util.Using.resource(ds.getConnection): c =>
        press.backend.repository.jdbc.JdbcFeedRepository.listSubscribedFeeds(c).head.lastRefresh.get
      afterFlushDbTs.isAfter(initialDbTs) shouldBe true
      math.abs(java.time.Duration.between(afterFlushDbTs, memTs).toNanos) should be <= 1000L

      // Error recovery: when priorErrorCount > 0, 304 MUST persist immediately and clear error_count
      scala.util.Using.resource(ds.getConnection): c =>
        press.backend.repository.jdbc.JdbcFeedRepository.recordFetchFailure(c, feedId, "temporary outage")
      // Flush must not overwrite error_count > 0 rows
      press.backend.cache.PressCache.current.recordFeedRefreshInMemory(
        feedId,
        java.time.Instant.now().plusSeconds(60),
        persistedToDb = false,
        Some(afterFlushDbTs)
      )
      press.backend.service.FeedService.flushPendingRefreshTimestamps(ds) shouldBe 0

      server.enqueue(MockResponse().setResponseCode(304))
      val okRecover = press.backend.service.FeedService.refreshSingleFeed(
        ds,
        feedId,
        feedUrl,
        cfg.maxFeedFetchBytes,
        priorErrorCount = 1,
        dbLastRefresh = Some(afterFlushDbTs),
        timestampPersistInterval = cfg.refresh.timestampPersistInterval
      )
      okRecover shouldBe true
      val recoveredRow = scala.util.Using.resource(ds.getConnection): c =>
        press.backend.repository.jdbc.JdbcFeedRepository.listSubscribedFeeds(c).head
      recoveredRow.errorCount shouldBe 0
      press.backend.cache.PressCache.current.pendingDirtyRefreshCount shouldBe 0
    finally
      server.shutdown()

  test("scheduled refresh tick publishes feed.refresh SSE event on new item and subsequent 304 or unchanged ticks stay quiet"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    val mem = "press_refresh_sse_notify"
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:$mem;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        refresh {
          enabled = true
          tick-interval = 120ms
          min-interval-per-feed = 60ms
          per-host-min-interval = 20ms
          parallelism = 2
          max-backoff-exponent = 4
        }
        metrics {
          enabled = true
          log-interval = 0s
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    try
      val feedUrl = server.url("/sse-feed.xml").toString
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"sseuser","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("sseuser", "secret12")
      var userId: UUID = ResourceId.newId()
      Get("/rest/user/profile") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        userId = UUID.fromString(responseAs[press.backend.api.dto.UserModel].id)
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"SSE Feed","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      val _ = server.takeRequest(1, TimeUnit.SECONDS)

      val eventsF =
        press.backend.realtime.UiUpdateNotifier
          .subscribe(userId)
          .take(2)
          .runFold(List.empty[press.backend.realtime.UiUpdateEvent])(_ :+ _)

      def ssePublishedCount: Long =
        press.backend.metrics.PressMetrics.current.registry.stats(reset = false)("sse.events.published").longValue()

      val publishedBefore = ssePublishedCount

      // 1) Scheduled tick ingests new item and emits feed.refresh SSE
      // 2) Subsequent scheduled tick gets 304 Not Modified -> no SSE
      // 3) Subsequent scheduled tick gets identical HTTP 200 body hash -> no SSE
      server.enqueue(
        MockResponse()
          .setBody(rssWithSecondItem)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
          .addHeader("ETag", "\"sse-v2\"")
      )
      server.enqueue(MockResponse().setResponseCode(304))
      server.enqueue(
        MockResponse()
          .setResponseCode(200)
          .setBody(rssWithSecondItem)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )

      val handle = FeedRefreshScheduler.start(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
      try
        val events = scala.concurrent.Await.result(eventsF, scala.concurrent.duration.DurationInt(5).seconds)
        val refreshEv = events.find(_.source == "feed.refresh").getOrElse(fail(s"expected feed.refresh event in $events"))
        refreshEv.treeChanged shouldBe true
        refreshEv.entriesChanged shouldBe true

        val reqUpdated = server.takeRequest(5, TimeUnit.SECONDS)
        reqUpdated should not be null
        eventually:
          ssePublishedCount shouldBe publishedBefore + 1L
          Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
            status shouldBe StatusCodes.OK
            responseAs[Entries].entries should have length 2

        val publishedAfterUpdate = ssePublishedCount

        // Keep an active subscriber attached while subsequent 304 and UnchangedHash ticks execute
        val extraKillSwitch =
          press.backend.realtime.UiUpdateNotifier
            .subscribe(userId)
            .viaMat(org.apache.pekko.stream.KillSwitches.single)(org.apache.pekko.stream.scaladsl.Keep.right)
            .to(org.apache.pekko.stream.scaladsl.Sink.ignore)
            .run()
        try
          val req304 = server.takeRequest(5, TimeUnit.SECONDS)
          req304 should not be null
          req304.getHeader("If-None-Match") shouldBe "\"sse-v2\""

          val reqUnchanged = server.takeRequest(5, TimeUnit.SECONDS)
          reqUnchanged should not be null
          Thread.sleep(100)
          ssePublishedCount shouldBe publishedAfterUpdate
        finally extraKillSwitch.shutdown()
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()

