package press.backend

import com.typesafe.config.ConfigFactory
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpCharsets
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.MediaTypes
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.BasicHttpCredentials
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout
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
import scala.concurrent.Await
import scala.concurrent.duration.*
import org.apache.pekko.http.scaladsl.marshalling.Marshal
import org.apache.pekko.http.scaladsl.model.Multipart
import org.apache.pekko.http.scaladsl.model.RequestEntity
import press.backend.api.dto.Category
import press.backend.api.dto.Entry
import press.backend.api.dto.Subscription
import spray.json.JsArray
import spray.json.JsString
import spray.json.enrichString

import java.util.UUID

@RunWith(classOf[JUnitRunner])
final class FeedRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given routeTestTimeout: RouteTestTimeout = RouteTestTimeout(15.seconds)
  private val missingUuid = "01900000-0000-7000-8000-000000099999"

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
    (PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system)), cfg, ds)

  private def rssFixture: String =
    val stream = getClass.getResourceAsStream("/feed/rss.xml")
    try Source.fromInputStream(stream, "UTF-8").mkString
    finally stream.close()

  private val rssWithModuleContent: String =
    """<?xml version="1.0" encoding="UTF-8"?>
      |<rss version="2.0" xmlns:content="http://purl.org/rss/1.0/modules/content/">
      |  <channel>
      |    <title>Module Feed</title>
      |    <link>http://localhost/</link>
      |    <item>
      |      <title>Encoded Item</title>
      |      <link>http://localhost/item1</link>
      |      <guid isPermaLink="false">encoded-guid-1</guid>
      |      <description><![CDATA[teaser only]]></description>
      |      <content:encoded><![CDATA[<p>full body html</p><img src="https://img.example/1.jpg" />]]></content:encoded>
      |    </item>
      |  </channel>
      |</rss>""".stripMargin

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
        val subUuid = responseAs[UUID]
        subUuid.version() shouldBe 7
        subUuid.variant() shouldBe 2
        val subId = subUuid.toString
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

  test("feed fetch reports FETCH_FAILED when upstream returns empty HTTP 200 body"):
    val server = MockWebServer()
    server.setDispatcher(new Dispatcher:
      override def dispatch(request: RecordedRequest): MockResponse =
        if request.getPath == "/rss.aspx" then MockResponse().setResponseCode(200).setBody("")
        else MockResponse().setResponseCode(404)
    )
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
    try
      val feedUrl = server.url("/rss.aspx").toString
      val (route, _, _) = routeWithDs("press_feed_routes_empty_body")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"u_empty","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("u_empty", "secret12")
      Post(
        "/rest/feed/fetch",
        HttpEntity(ContentTypes.`application/json`, s"""{"url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.InternalServerError
        val err = responseAs[ApiError]
        err.code shouldBe Some("FETCH_FAILED")
        err.error shouldBe "empty response body (not an RSS or Atom feed)"
    finally server.shutdown()

  test("feed log URL sanitizer strips credentials and control characters"):
    press.backend.service.FeedService.urlForLog("https://alice:s3cr3t@example.com/rss?a=1") shouldBe
      "https://example.com/rss?a=1"
    press.backend.service.FeedService.sanitizeForLog("bad\r\nline\tmsg") shouldBe "bad  line msg"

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
        val subId = responseAs[UUID]
        subId.version() shouldBe 7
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
    server.setDispatcher(new Dispatcher:
      override def dispatch(request: RecordedRequest): MockResponse =
        if request.getPath == "/page" then
          MockResponse()
            .setBody("<html><body>home</body></html>")
            .addHeader("Content-Type", "text/html; charset=utf-8")
        else MockResponse().setResponseCode(404)
    )
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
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

  test("feed fetch discovers feed URL and title from HTML page with alternate link"):
    val server = MockWebServer()
    server.start()
    try
      val feedUrl = server.url("/nhpr.rss").toString
      val html =
        s"""<!DOCTYPE html>
           |<html><head>
           |  <title>Latest from NHPR RSS</title>
           |  <link type="application/rss+xml" rel="alternate" title="Latest from NHPR RSS" href="$feedUrl">
           |</head><body>Page</body></html>""".stripMargin
      server.enqueue(
        MockResponse()
          .setBody(html)
          .addHeader("Content-Type", "text/html; charset=utf-8")
      )
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val htmlPageUrl = server.url("/latest-from-nhpr-rss").toString
      val (route, _, _) = routeWithDs("press_feed_routes_html_discover_fetch")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"df1","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("df1", "secret12")
      Post(
        "/rest/feed/fetch",
        HttpEntity(ContentTypes.`application/json`, s"""{"url":"$htmlPageUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val info = responseAs[FeedInfo]
        info.url shouldBe feedUrl
        info.title shouldBe Some("Test Feed")
    finally server.shutdown()

  test("subscribe discovers feed from HTML page and creates subscription with canonical feed URL"):
    val server = MockWebServer()
    server.start()
    try
      val feedUrl = server.url("/nhpr.rss").toString
      val html =
        s"""<!DOCTYPE html>
           |<html><head>
           |  <title>Latest from NHPR RSS</title>
           |  <link type="application/rss+xml" rel="alternate" title="Latest from NHPR RSS" href="$feedUrl">
           |</head><body>Page</body></html>""".stripMargin
      server.enqueue(
        MockResponse()
          .setBody(html)
          .addHeader("Content-Type", "text/html; charset=utf-8")
      )
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val htmlPageUrl = server.url("/latest-from-nhpr-rss").toString
      val (route, _, _) = routeWithDs("press_feed_routes_html_discover_sub")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"ds1","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("ds1", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"NHPR","url":"$htmlPageUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val subId = responseAs[UUID]
        subId.version() shouldBe 7
        Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val sub = responseAs[Subscription]
          sub.feedUrl shouldBe Some(feedUrl)
    finally server.shutdown()

  test("entriesAsFeed star tag markMultiple refreshAll export and opml import"):
    val server = MockWebServer()
    (0 until 6).foreach: _ =>
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
    server.start()
    try
      val feedUrl = server.url("/feed.xml").toString
      val importUrl = server.url("/imported.xml").toString
      val (route, _, _) = routeWithDs("press_phase4_misc")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"opmlu","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("opmlu", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"Primary","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      Get("/rest/category/entriesAsFeed?id=all&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val rss = responseAs[String]
        rss should include("<rss")
        rss should include("Hello Item")
      Get(s"/rest/feed/entriesAsFeed?id=$subId") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        responseAs[String] should include("<rss")
      var entryId = ""
      Get(s"/rest/feed/entries?id=$subId") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        entryId = responseAs[Entries].entries.head.id
      Post(
        "/rest/entry/star",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"id":"$entryId","feedId":"$subId","starred":true}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Post(
        "/rest/entry/tag",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"entryId":"$entryId","tags":["alpha","beta"]}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/entry/tags") ~> addCredentials(creds) ~> route ~> check:
        val tagsJson = responseAs[String].parseJson
        val tagList = tagsJson match
          case ja: JsArray => ja.elements.collect { case JsString(s) => s }.toList
          case _ => Nil
        tagList should contain theSameElementsAs List("alpha", "beta")
      Post(
        "/rest/entry/markMultiple",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"requests":[{"id":"$entryId","read":true}]}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/feed/refreshAll") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/feed/export") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        responseAs[String] should include("xmlUrl=")
        responseAs[String] should include(feedUrl)
      val opml =
        s"""<?xml version="1.0" encoding="UTF-8"?>
           |<opml version="1.0"><head/><body>
           |  <outline text="Imp" xmlUrl="$importUrl" type="rss"/>
           |</body></opml>""".stripMargin
      val form = Multipart.FormData(
        Multipart.FormData.BodyPart(
          "file",
          HttpEntity(MediaTypes.`application/xml`.toContentType(HttpCharsets.`UTF-8`), opml),
          Map("filename" -> "i.opml")
        )
      )
      val entity = Await.result(Marshal(form).to[RequestEntity], 5.seconds)
      Post("/rest/feed/import").withEntity(entity) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
        val tree = responseAs[Category]
        val feedUrls =
          tree.feeds.flatMap(_.feedUrl) ++ tree.children.flatMap(_.feeds.flatMap(_.feedUrl))
        feedUrls should contain(importUrl)
    finally server.shutdown()

  test("feed get modify and unsubscribe"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/feed.xml").toString
      val (route, _, _) = routeWithDs("press_feed_get_modify")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"gmu","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("gmu", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"title":"Alpha","url":"$feedUrl"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        responseAs[Subscription].name shouldBe Some("Alpha")
      Post(
        "/rest/feed/modify",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"id":"$subId","name":"Beta"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        responseAs[Subscription].name shouldBe Some("Beta")
      Post(
        "/rest/feed/unsubscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$subId"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.NotFound
    finally server.shutdown()

  test("subscription filter, entry get, readType READ"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/feed.xml").toString
      val (route, _, _) = routeWithDs("press_feed_filter_read")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"fr","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("fr", "secret12")
      var subId = ""
      var eid = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"F","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      Get(s"/rest/feed/entries?id=$subId&readType=ALL&includeContent=false") ~> addCredentials(creds) ~> route ~> check:
        val ent0 = responseAs[Entries]
        ent0.entries should have length 1
        ent0.entries.head.content shouldBe empty
        eid = ent0.entries.head.id
      Get(s"/rest/entry/get?id=$eid") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val one = responseAs[Entry]
        one.content.nonEmpty shouldBe true
      Post(
        "/rest/feed/modify",
        HttpEntity(
          ContentTypes.`application/json`,
          s"""{"id":"$subId","filter":"nomatch"}"""
        )
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Entries].entries shouldBe empty
      Get("/rest/category/entries?id=all&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Entries].entries shouldBe empty
      Post(
        "/rest/feed/modify",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$subId","filter":"Hello"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get(s"/rest/feed/entries?id=$subId&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Entries].entries should have length 1
      Post(
        "/rest/entry/mark",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$eid","read":true}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get(s"/rest/feed/entries?id=$subId&readType=UNREAD") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Entries].entries shouldBe empty
      Get(s"/rest/feed/entries?id=$subId&readType=READ") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Entries].entries should have length 1
    finally server.shutdown()

  test("entry detail returns module content while list includeContent=false hides body"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssWithModuleContent)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/mod.xml").toString
      val (route, _, _) = routeWithDs("press_feed_module_content")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"mc","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("mc", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"M","url":"$feedUrl"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      var eid = ""
      Get(s"/rest/feed/entries?id=$subId&readType=ALL&includeContent=false") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val list = responseAs[Entries]
        list.entries should have length 1
        list.entries.head.content shouldBe empty
        eid = list.entries.head.id
      Get(s"/rest/entry/get?id=$eid") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val one = responseAs[Entry]
        one.content.getOrElse("") should include("<p>full body html</p>")
        one.content.getOrElse("") should include("""<img src="https://img.example/1.jpg" />""")
    finally server.shutdown()

  test("feed modify changes subscription URL"):
    val server = MockWebServer()
    val rss = rssFixture
    val ok =
      MockResponse()
        .setBody(rss)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    server.enqueue(ok)
    server.enqueue(ok)
    server.start()
    try
      val urlOne = server.url("/one.xml").toString
      val urlTwo = server.url("/two.xml").toString
      val (route, _, _) = routeWithDs("press_feed_modify_url")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"mfu","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("mfu", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"T","url":"$urlOne"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Subscription].feedUrl shouldBe Some(urlOne)
      Post(
        "/rest/feed/modify",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$subId","url":"$urlTwo"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get(s"/rest/feed/get/$subId") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Subscription].feedUrl shouldBe Some(urlTwo)
    finally server.shutdown()

  test("feed modify URL rejects duplicate of another subscription"):
    val server = MockWebServer()
    val rss = rssFixture
    val ok =
      MockResponse()
        .setBody(rss)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    server.enqueue(ok)
    server.enqueue(ok)
    server.enqueue(ok)
    server.start()
    try
      val urlA = server.url("/a.xml").toString
      val urlB = server.url("/b.xml").toString
      val (route, _, _) = routeWithDs("press_feed_modify_url_dup")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"mfd","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("mfd", "secret12")
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"A","url":"$urlA"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      var subB = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"B","url":"$urlB"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subB = responseAs[UUID].toString
      Post(
        "/rest/feed/modify",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$subB","url":"$urlA"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.BadRequest
        responseAs[ApiError].error shouldBe "already subscribed"
    finally server.shutdown()

  test("feed refresh route returns unauthorized without credentials"):
    val (route, _, _) = routeWithDs("press_feed_refresh_auth")
    Get(s"/rest/feed/refresh?id=$missingUuid") ~> route ~> check:
      status shouldBe StatusCodes.Unauthorized

  test("feed refresh route returns bad request for invalid subscription id format"):
    val (route, _, _) = routeWithDs("press_feed_refresh_bad_id")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"ref","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("ref", "secret12")
    Get("/rest/feed/refresh?id=abc") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
    Get("/rest/feed/refresh?id=999") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest

  test("feed refresh route returns clear not found message for missing subscription id"):
    val (route, _, _) = routeWithDs("press_feed_refresh_missing")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"ref2","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("ref2", "secret12")
    Get(s"/rest/feed/refresh?id=$missingUuid") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.NotFound
      val body = responseAs[ApiError]
      body.code shouldBe Some("NOT_FOUND")

  test("favicon route rejects invalid UUID subscription id"):
    val (route, _, _) = routeWithDs("press_feed_favicon_bad")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"fv","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("fv", "secret12")
    Get("/rest/feed/favicon/abc") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
    Get("/rest/feed/favicon/99999") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest

  test("favicon route returns not found for unknown subscription"):
    val (route, _, _) = routeWithDs("press_feed_favicon_nf")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"fv2","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("fv2", "secret12")
    Get(s"/rest/feed/favicon/$missingUuid") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.NotFound

  test("subscription UUIDs enforce per-user tenant isolation"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      val feedUrl = server.url("/iso.xml").toString
      val (route, _, _) = routeWithDs("press_feed_tenant_iso")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"owner","password":"secret12","email":"o@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Post(
        "/rest/user/register",
        HttpEntity(ContentTypes.`application/json`, """{"name":"intruder","password":"secret12","email":"i@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val owner = BasicHttpCredentials("owner", "secret12")
      val intruder = BasicHttpCredentials("intruder", "secret12")
      var subId = ""
      Post(
        "/rest/feed/subscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"title":"Owned","url":"$feedUrl"}""")
      ) ~> addCredentials(owner) ~> route ~> check:
        status shouldBe StatusCodes.OK
        subId = responseAs[UUID].toString
      Get(s"/rest/feed/get/$subId") ~> addCredentials(intruder) ~> route ~> check:
        status shouldBe StatusCodes.NotFound
      Get(s"/rest/feed/entries?id=$subId") ~> addCredentials(intruder) ~> route ~> check:
        status shouldBe StatusCodes.NotFound
      Post(
        "/rest/feed/modify",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$subId","name":"Stolen"}""")
      ) ~> addCredentials(intruder) ~> route ~> check:
        status shouldBe StatusCodes.NotFound
      Post(
        "/rest/feed/unsubscribe",
        HttpEntity(ContentTypes.`application/json`, s"""{"id":"$subId"}""")
      ) ~> addCredentials(intruder) ~> route ~> check:
        status shouldBe StatusCodes.NotFound
    finally server.shutdown()

  test("feed fetch discovers /rss fallback from empty /rss.aspx and uses homepage title when feed title is empty"):
    val untitledRss =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<rss version="2.0"><channel><title /><link>https://unhwildcats.com/rss/</link><description />
        |<item><title>Game Day</title><link>https://unhwildcats.com/story/1</link><guid>s1</guid></item>
        |</channel></rss>""".stripMargin
    val server = MockWebServer()
    server.setDispatcher(new Dispatcher:
      override def dispatch(request: RecordedRequest): MockResponse =
        request.getPath match
          case "/rss.aspx" => MockResponse().setResponseCode(200).setBody("")
          case "/" =>
            MockResponse()
              .setResponseCode(200)
              .addHeader("Content-Type", "text/html; charset=utf-8")
              .setBody("<html><head><title>UNH Athletics</title></head><body>Home</body></html>")
          case "/rss" => MockResponse().setResponseCode(302).addHeader("Location", "/api/v2/rss/xml")
          case "/api/v2/rss/xml" =>
            MockResponse()
              .setResponseCode(200)
              .addHeader("Content-Type", "application/xml; charset=utf-8")
              .setBody(untitledRss)
          case _ => MockResponse().setResponseCode(404)
    )
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
    try
      val (route, _, _) = routeWithDs("press_feed_unh_discovery")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"unh","password":"secret12","email":"u@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("unh", "secret12")
      Post(
        "/rest/feed/fetch",
        HttpEntity(ContentTypes.`application/json`, s"""{"url":"${server.url("/rss.aspx")}"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val info = responseAs[FeedInfo]
        info.url shouldBe server.url("/api/v2/rss/xml").toString
        info.title shouldBe Some("UNH Athletics")
      // Direct fetch of untitled feed falls back to hostname rather than raw feed link URL
      Post(
        "/rest/feed/fetch",
        HttpEntity(ContentTypes.`application/json`, s"""{"url":"${server.url("/api/v2/rss/xml")}"}""")
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val info = responseAs[FeedInfo]
        info.url shouldBe server.url("/api/v2/rss/xml").toString
        info.title shouldBe Some(server.getHostName.stripPrefix("www."))
    finally server.shutdown()
