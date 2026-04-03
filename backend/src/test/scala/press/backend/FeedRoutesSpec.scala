package press.backend

import com.typesafe.config.ConfigFactory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.BasicHttpCredentials
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.JsonFormats.given
import press.backend.api.PressRoutes
import press.backend.api.dto.ApiError
import press.backend.api.dto.Entries
import press.backend.api.dto.FeedInfo
import press.backend.feed.RssHttpFetch
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner

import scala.io.Source

@RunWith(classOf[JUnitRunner])
final class FeedRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:

  private def routeWithDs(memName: String): (Route, AppConfig, javax.sql.DataSource) =
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:${memName};DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    (PressRoutes.build(ds, cfg), cfg, ds)

  private def rssFixture: String =
    val stream = getClass.getResourceAsStream("/feed/rss.xml")
    try Source.fromInputStream(stream, "UTF-8").mkString
    finally stream.close()

  test("subscribe fetches RSS, entries list, entry mark read, feed mark"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/feed.xml").toString
      val (route, _, _) = routeWithDs("press_feed_routes_a")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("admin", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"My Feed","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val subId = responseAs[Long]
        subId should be > 0L
        Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val ent = responseAs[Entries]
          ent.entries should have length 1
          ent.entries.head.read shouldBe false
          val eid = ent.entries.head.id
          Post(
            "/rest/entry/mark",
            HttpEntity(ContentTypes.`application/json`, s"""{"id":"$eid","read":true}""")
          ) ~> addCredentials(creds) ~> route ~> check:
            status shouldBe StatusCodes.OK
            Get(s"/rest/feed/entries?id=$subId&readType=UNREAD") ~> addCredentials(creds) ~> route ~> check:
              responseAs[Entries].entries shouldBe empty
    finally server.shutdown()

  test("feed fetch returns title without persisting"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/x.xml").toString
      val (route, _, _) = routeWithDs("press_feed_routes_b")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"u2","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("u2", "secret12")
      Post(
        "/rest/feed/fetch",
        HttpEntity(ContentTypes.`application/json`, s"""{"url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val info = responseAs[FeedInfo]
        info.title shouldBe Some("Test Feed")
    finally server.shutdown()

  test("subscribe follows redirect then succeeds when final response is RSS"):
    val server = MockWebServer()
    server.start()
    try
      val afterRedirect = server.url("/final.xml").toString
      server.enqueue(
        MockResponse()
          .setResponseCode(302)
          .addHeader("Location", afterRedirect)
      )
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val feedUrl = server.url("/start.xml").toString
      val (route, _, _) = routeWithDs("press_feed_routes_redirect_ok")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"r1","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("r1", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Redir","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val subId = responseAs[Long]
        subId should be > 0L
    finally server.shutdown()

  test("subscribe returns service unavailable when redirect limit is exceeded"):
    val server = MockWebServer()
    server.start()
    try
      val loop = server.url("/loop").toString
      (0 until 8).foreach: _ =>
        server.enqueue(
          MockResponse()
            .setResponseCode(302)
            .addHeader("Location", loop)
        )
      val feedUrl = server.url("/start").toString
      val (route, _, _) = routeWithDs("press_feed_routes_redirect_cap")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"r2","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("r2", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"X","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.ServiceUnavailable
        val err = responseAs[ApiError]
        err.code shouldBe Some("FETCH_FAILED")
        err.error shouldBe s"too many HTTP redirects (limit is ${RssHttpFetch.MaxRedirects})"
    finally server.shutdown()

  test("subscribe returns service unavailable when redirect omits Location"):
    val server = MockWebServer()
    server.enqueue(MockResponse().setResponseCode(302))
    server.start()
    try
      val feedUrl = server.url("/noloc").toString
      val (route, _, _) = routeWithDs("press_feed_routes_redirect_noloc")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"r3","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("r3", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"X","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.ServiceUnavailable
        val err = responseAs[ApiError]
        err.code shouldBe Some("FETCH_FAILED")
        err.error shouldBe "HTTP redirect (302) missing Location header"
    finally server.shutdown()

  test("subscribe returns service unavailable when response is HTML not a feed"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody("<html><body>home</body></html>")
        .addHeader("Content-Type", "text/html; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/page").toString
      val (route, _, _) = routeWithDs("press_feed_routes_html")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"h1","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("h1", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"X","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.ServiceUnavailable
        val err = responseAs[ApiError]
        err.code shouldBe Some("FETCH_FAILED")
        err.error shouldBe "response appears to be HTML, not an RSS or Atom feed"
    finally server.shutdown()
