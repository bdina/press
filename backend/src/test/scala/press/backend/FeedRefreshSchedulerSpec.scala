package press.backend

import com.typesafe.config.ConfigFactory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.apache.pekko.actor.ActorSystem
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
import scala.io.Source
import scala.concurrent.duration.*

@RunWith(classOf[JUnitRunner])
final class FeedRefreshSchedulerSpec
    extends AnyFunSuite,
      Matchers,
      ScalatestRouteTest,
      Eventually:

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
    val route = PressRoutes.build(ds, cfg)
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
      val handle = FeedRefreshScheduler.start(ds, cfg)
      try
        eventually:
          Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
            status shouldBe StatusCodes.OK
            responseAs[Entries].entries should have length 2
      finally handle.foreach(_.cancel())
    finally
      server.shutdown()
