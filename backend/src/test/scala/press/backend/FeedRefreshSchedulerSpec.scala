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
      var subId = 0L
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"Sched Feed","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[Long]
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
      var subId = 0L
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"Sched Feed 2","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[Long]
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
      var subId = 0L
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Feed 304","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[Long]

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
      var subId = 0L
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Feed Hash","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[Long]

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

