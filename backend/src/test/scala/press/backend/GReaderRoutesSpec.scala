package press.backend

import com.typesafe.config.ConfigFactory
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.HttpHeader
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.BasicHttpCredentials
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.JsonFormats.given
import press.backend.api.PressRoutes
import press.backend.api.dto.ProfileSaveResponse
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.greader.GReaderService
import press.backend.greader.GReaderSessionStore
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.ResourceId
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import spray.json.*

import java.sql.Statement
import java.util.UUID
import scala.concurrent.duration.*
import scala.util.Using

@RunWith(classOf[JUnitRunner])
final class GReaderRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:

  given routeTestTimeout: RouteTestTimeout = RouteTestTimeout(15.seconds)

  private def routeWithDs(memName: String): Route =
    routeWithDataSource(memName)._1

  private def routeWithDataSource(memName: String): (Route, javax.sql.DataSource) =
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
    (PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system)), ds)

  private def userIdByName(ds: javax.sql.DataSource, name: String): UUID =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findByName(c, name).map(_.id).getOrElse(fail(s"user $name missing"))

  private def insertFeedWithUnreadEntry(ds: javax.sql.DataSource, userId: UUID): UUID =
    Using.resource(ds.getConnection): c =>
      val feedId = ResourceId.newId()
      Using.resource(
        c.prepareStatement("INSERT INTO feed (id, rss_url, title, error_count) VALUES (?, ?, ?, 0)")
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "https://example.com/feed.xml")
        st.setString(3, "Example")
        val _ = st.executeUpdate()
      val subId = ResourceId.newId()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (id, user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, NULL, ?, 0)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, subId)
        ResourceId.setUuid(st, 2, userId)
        ResourceId.setUuid(st, 3, feedId)
        st.setString(4, "My sub")
        val _ = st.executeUpdate()
      val entryId = Using.resource(
        c.prepareStatement(
          "INSERT INTO feed_entry (feed_id, guid, url) VALUES (?, ?, ?)",
          Statement.RETURN_GENERATED_KEYS
        )
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "guid-1")
        st.setString(3, "https://example.com/p/1")
        val _ = st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      Using.resource(
        c.prepareStatement(
          "INSERT INTO feed_entry_content (entry_id, title, content) VALUES (?, ?, ?)"
        )
      ): st =>
        st.setLong(1, entryId)
        st.setString(2, "Post title")
        st.setString(3, "Hello")
        val _ = st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
            |VALUES (?, ?, ?, FALSE, FALSE)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, userId)
        ResourceId.setUuid(st, 2, subId)
        st.setLong(3, entryId)
        val _ = st.executeUpdate()
      c.commit()
      subId

  test("ClientLogin fails without reader API password"):
    val route = routeWithDs("greader_a")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    Get("/api/greader.php/accounts/ClientLogin?Email=admin&Passwd=apipass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String] should include("Error=")

  test("ClientLogin and subscription list with reader API password"):
    val route = routeWithDs("greader_b")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val web = BasicHttpCredentials("admin", "webpass123")
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val apiPass =
        responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
          fail("expected generated reader API password")
        )
      Get(s"/api/greader.php/accounts/ClientLogin?Email=admin&Passwd=$apiPass") ~> route ~> check:
        status shouldBe StatusCodes.OK
        val txt = responseAs[String]
        txt should include("Auth=")
        txt should include("SID=")
        txt should include("LSID=null")
        val authLine = txt.linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth"))
        val authVal = authLine.stripPrefix("Auth=").trim
        authVal should include("/")
        Get("/api/greader.php/reader/api/0/user-info?output=json") ~>
          addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val ui = responseAs[String].parseJson.asJsObject
          ui.fields("userId").asInstanceOf[JsString].value shouldBe "admin"
          ui.fields("userEmail").asInstanceOf[JsString].value shouldBe "a@b.c"
        Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
          addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          responseAs[String] should include("subscriptions")
        val authCanonicalStyle = authVal.replace('/', '|')
        Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
          addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authCanonicalStyle")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          responseAs[String] should include("subscriptions")
        Get(
          "/api/greader.php/reader/api/0/stream/items/ids?output=json&n=10&s=user/-/state/com.google/reading-list"
        ) ~> addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val body = responseAs[String].parseJson.asJsObject
          body.fields should contain key "itemRefs"

  test("tag list, unread-count, uncategorized subscription shape for NetNewsWire parity"):
    val route = routeWithDs("greader_c")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"u1","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val web = BasicHttpCredentials("u1", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    Get(s"/api/greader.php/accounts/ClientLogin?Email=u1&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      val txt = responseAs[String]
      val authVal = txt.linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
      Get("/api/greader.php/reader/api/0/tag/list?output=json") ~>
        addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val tagObj = responseAs[String].parseJson.asJsObject
        val tagIds =
          tagObj.fields("tags").asInstanceOf[JsArray].elements.map(_.asJsObject.fields("id").asInstanceOf[JsString].value).toSet
        tagIds should contain(GReaderService.StarredStream)
        tagIds should contain(GReaderService.ReadingListStream)
        tagIds should contain(GReaderService.labelStreamId(GReaderService.UncategorizedFolderStreamName))
      Get("/api/greader.php/reader/api/0/unread-count?output=json") ~>
        addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val uc = responseAs[String].parseJson.asJsObject
        uc.fields should contain key "max"
        uc.fields should contain key "unreadcounts"
      val server = MockWebServer()
      val rssXml =
        """<?xml version="1.0"?><rss version="2.0"><channel><title>T</title>
          |<item><title>I</title><link>http://x</link><guid>g1</guid></item></channel></rss>""".stripMargin
      server.enqueue(MockResponse().setBody(rssXml).addHeader("Content-Type", "application/rss+xml"))
      server.start()
      try
        val feedUrl = server.url("/f.xml").toString
        Post(
          "/rest/feed/subscribe",
          HttpEntity(ContentTypes.`application/json`, s"""{"title":"Sub1","url":"$feedUrl"}""")
        ) ~> addCredentials(web) ~> route ~> check:
          status shouldBe StatusCodes.OK
        Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
          addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val subObj = responseAs[String].parseJson.asJsObject
          val subs = subObj.fields("subscriptions").asInstanceOf[JsArray].elements
          subs should have length 1
          val streamId = subs.head.asJsObject.fields("id").asInstanceOf[JsString].value
          streamId should startWith("feed/")
          ResourceId.parse(streamId.stripPrefix("feed/")).map(_.version()) shouldBe Some(7)
          val cats = subs.head.asJsObject.fields("categories").asInstanceOf[JsArray].elements
          cats should have length 1
          cats.head.asJsObject.fields("label").asInstanceOf[JsString].value shouldBe "Uncategorized"
        val uncategorizedStream = GReaderService.labelStreamId(GReaderService.UncategorizedFolderStreamName)
        Get(
          s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=10&s=$uncategorizedStream"
        ) ~> addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val body = responseAs[String].parseJson.asJsObject
          body.fields should contain key "itemRefs"
          body.fields("itemRefs").asInstanceOf[JsArray].elements should not be empty
      finally server.shutdown()

  test("unread stream with xt matches unread max; contents roundtrip; xt hides read"):
    val (route, ds) = routeWithDataSource("greader_unread_xt")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"u2","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val userId = userIdByName(ds, "u2")
    val subId = insertFeedWithUnreadEntry(ds, userId)
    val web = BasicHttpCredentials("u2", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=u2&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    Get(s"/rest/feed/entries?id=$subId&readType=ALL&offset=0&limit=10&order=DESC") ~>
      addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val webEntries = responseAs[String].parseJson.asJsObject.fields("entries").asInstanceOf[JsArray].elements
      webEntries should have length 1
      webEntries.head.asJsObject.fields("published").asInstanceOf[JsNumber].value.toLong should be > 0L
    Get("/api/greader.php/reader/api/0/unread-count?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val uc = responseAs[String].parseJson.asJsObject
      uc.fields("max").asInstanceOf[JsNumber].value.toInt shouldBe 1
    val rl = GReaderService.ReadingListStream
    val xr = GReaderService.ReadStateStream
    var unreadStatusId = 0L
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl&xt=$xr"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val body = responseAs[String].parseJson.asJsObject
      val refs = body.fields("itemRefs").asInstanceOf[JsArray].elements
      refs should have length 1
      val statusIdStr = refs.head.asJsObject.fields("id").asInstanceOf[JsString].value
      unreadStatusId = statusIdStr.toLong
    Get("/api/greader.php/reader/api/0/token") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val tok = responseAs[String].trim
      tok.length shouldBe GReaderSessionStore.actionTokenWireLength
      val hex = java.lang.Long.toHexString(unreadStatusId)
      val encodedToken = java.net.URLEncoder.encode(tok + "\n", "UTF-8")
      val form =
        s"T=$encodedToken&output=json&i=tag%3Agoogle.com%2C2005%3Areader%2Fitem%2F$hex"
      Post(
        "/api/greader.php/reader/api/0/stream/items/contents",
        HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, form)
      ) ~> addHeader(authH) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val cj = responseAs[String].parseJson.asJsObject
        val items = cj.fields("items").asInstanceOf[JsArray].elements
        items should have length 1
        items.head.asJsObject.fields("id").asInstanceOf[JsString].value shouldBe
          f"tag:google.com,2005:reader/item/$unreadStatusId%016x"
        val originStream = items.head.asJsObject.fields("origin").asJsObject.fields("streamId").asInstanceOf[JsString].value
        originStream shouldBe s"feed/$subId"
        val publishedSec = items.head.asJsObject.fields("published").asInstanceOf[JsNumber].value.toLong
        publishedSec should be > 0L
    Using.resource(ds.getConnection): c =>
      Using.resource(
        c.prepareStatement("UPDATE feed_entry_status SET is_read = TRUE WHERE user_id = ? AND id = ?")
      ): st =>
        ResourceId.setUuid(st, 1, userId)
        st.setLong(2, unreadStatusId)
        val _ = st.executeUpdate()
      c.commit()
    press.backend.cache.PressCache.current.invalidateUnreadStats(userId)
    Get("/api/greader.php/reader/api/0/unread-count?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String].parseJson.asJsObject.fields("max").asInstanceOf[JsNumber].value.toInt shouldBe 0
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl&xt=$xr"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val after = responseAs[String].parseJson.asJsObject
      after.fields("itemRefs").asInstanceOf[JsArray].elements should have length 0

  test("ot uses inserted_at when published is null"):
    val (route, ds) = routeWithDataSource("greader_ot_null_pub")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"u3a","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val u3aId = userIdByName(ds, "u3a")
    val insertedAt = java.time.Instant.now.minusSeconds(60)
    Using.resource(ds.getConnection): c =>
      val feedId = ResourceId.newId()
      Using.resource(
        c.prepareStatement("INSERT INTO feed (id, rss_url, title, error_count) VALUES (?, ?, ?, 0)")
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "https://example.com/np.xml")
        st.setString(3, "Np")
        val _ = st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (id, user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, NULL, ?, 0)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, ResourceId.newId())
        ResourceId.setUuid(st, 2, u3aId)
        ResourceId.setUuid(st, 3, feedId)
        st.setString(4, "Np")
        val _ = st.executeUpdate()
      val eId = Using.resource(
        c.prepareStatement(
          "INSERT INTO feed_entry (feed_id, guid, url, published, inserted_at) VALUES (?, ?, ?, NULL, ?)",
          Statement.RETURN_GENERATED_KEYS
        )
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "guid-np")
        st.setString(3, "https://example.com/np/1")
        st.setTimestamp(4, java.sql.Timestamp.from(insertedAt))
        val _ = st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      Using.resource(
        c.prepareStatement("INSERT INTO feed_entry_content (entry_id, title, content) VALUES (?, ?, ?)")
      ): st =>
        st.setLong(1, eId)
        st.setString(2, "No pub")
        st.setString(3, "body")
        st.executeUpdate()
      c.commit()
    val web = BasicHttpCredentials("u3a", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=u3a&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    val rl = GReaderService.ReadingListStream
    val otSeconds = insertedAt.minusSeconds(120).getEpochSecond
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl&ot=$otSeconds"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val refs = responseAs[String].parseJson.asJsObject.fields("itemRefs").asInstanceOf[JsArray].elements
      refs should have length 1

  test("ot excludes item when published is older than ot even if inserted_at is new"):
    val (route, ds) = routeWithDataSource("greader_ot_old_pub")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"u3b","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val u3bId = userIdByName(ds, "u3b")
    val backdatedPublished = java.time.Instant.now.minusSeconds(7L * 24 * 3600)
    val recentInsertedAt = java.time.Instant.now.minusSeconds(60)
    Using.resource(ds.getConnection): c =>
      val feedId = ResourceId.newId()
      Using.resource(
        c.prepareStatement("INSERT INTO feed (id, rss_url, title, error_count) VALUES (?, ?, ?, 0)")
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "https://example.com/backdated.xml")
        st.setString(3, "Backdated")
        val _ = st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (id, user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, NULL, ?, 0)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, ResourceId.newId())
        ResourceId.setUuid(st, 2, u3bId)
        ResourceId.setUuid(st, 3, feedId)
        st.setString(4, "Backdated")
        val _ = st.executeUpdate()
      val eId = Using.resource(
        c.prepareStatement(
          "INSERT INTO feed_entry (feed_id, guid, url, published, inserted_at) VALUES (?, ?, ?, ?, ?)",
          Statement.RETURN_GENERATED_KEYS
        )
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "guid-backdated")
        st.setString(3, "https://example.com/backdated/p1")
        st.setTimestamp(4, java.sql.Timestamp.from(backdatedPublished))
        st.setTimestamp(5, java.sql.Timestamp.from(recentInsertedAt))
        val _ = st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      Using.resource(
        c.prepareStatement("INSERT INTO feed_entry_content (entry_id, title, content) VALUES (?, ?, ?)")
      ): st =>
        st.setLong(1, eId)
        st.setString(2, "Backdated post")
        st.setString(3, "body")
        st.executeUpdate()
      c.commit()
    val web = BasicHttpCredentials("u3b", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=u3b&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    val rl = GReaderService.ReadingListStream
    val otSeconds = recentInsertedAt.minusSeconds(120).getEpochSecond
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl&ot=$otSeconds"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val refs = responseAs[String].parseJson.asJsObject.fields("itemRefs").asInstanceOf[JsArray].elements
      refs should have length 0

  test("ot includes item when published is newer than ot despite old inserted_at; crawlTimeMsec stays inserted_at"):
    val (route, ds) = routeWithDataSource("greader_ot_pub_wins")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"u3c","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val u3cId = userIdByName(ds, "u3c")
    val oldInsertedAt = java.time.Instant.now.minusSeconds(7L * 24 * 3600)
    val newerPublished = java.time.Instant.now.minusSeconds(120)
    Using.resource(ds.getConnection): c =>
      val feedId = ResourceId.newId()
      Using.resource(
        c.prepareStatement("INSERT INTO feed (id, rss_url, title, error_count) VALUES (?, ?, ?, 0)")
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "https://example.com/pubwin.xml")
        st.setString(3, "PubWin")
        val _ = st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (id, user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, NULL, ?, 0)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, ResourceId.newId())
        ResourceId.setUuid(st, 2, u3cId)
        ResourceId.setUuid(st, 3, feedId)
        st.setString(4, "PubWin")
        val _ = st.executeUpdate()
      val eId = Using.resource(
        c.prepareStatement(
          "INSERT INTO feed_entry (feed_id, guid, url, published, inserted_at) VALUES (?, ?, ?, ?, ?)",
          Statement.RETURN_GENERATED_KEYS
        )
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "guid-pubwin")
        st.setString(3, "https://example.com/pubwin/p1")
        st.setTimestamp(4, java.sql.Timestamp.from(newerPublished))
        st.setTimestamp(5, java.sql.Timestamp.from(oldInsertedAt))
        val _ = st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      Using.resource(
        c.prepareStatement("INSERT INTO feed_entry_content (entry_id, title, content) VALUES (?, ?, ?)")
      ): st =>
        st.setLong(1, eId)
        st.setString(2, "Pub wins")
        st.setString(3, "body")
        st.executeUpdate()
      c.commit()
    val web = BasicHttpCredentials("u3c", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=u3c&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    val rl = GReaderService.ReadingListStream
    val otSeconds = java.time.Instant.now.minusSeconds(600).getEpochSecond
    var statusId = 0L
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl&ot=$otSeconds"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val body = responseAs[String].parseJson.asJsObject
      val refs = body.fields("itemRefs").asInstanceOf[JsArray].elements
      refs should have length 1
      statusId = refs.head.asJsObject.fields("id").asInstanceOf[JsString].value.toLong
    var tok = ""
    Get("/api/greader.php/reader/api/0/token") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      tok = responseAs[String].trim
    val hex = java.lang.Long.toHexString(statusId)
    val form = s"T=${java.net.URLEncoder.encode(tok, "UTF-8")}&output=json&i=tag%3Agoogle.com%2C2005%3Areader%2Fitem%2F$hex"
    Post(
      "/api/greader.php/reader/api/0/stream/items/contents",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, form)
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val cj = responseAs[String].parseJson.asJsObject
      val items = cj.fields("items").asInstanceOf[JsArray].elements
      items should have length 1
      val crawlMs = items.head.asJsObject.fields("crawlTimeMsec").asInstanceOf[JsString].value.toLong
      crawlMs shouldBe oldInsertedAt.toEpochMilli
      val pubSec = items.head.asJsObject.fields("published").asInstanceOf[JsNumber].value.toLong
      pubSec shouldBe newerPublished.getEpochSecond
    val futureOtSeconds = java.time.Instant.now.plusSeconds(60).getEpochSecond
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl&ot=$futureOtSeconds"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val after = responseAs[String].parseJson.asJsObject
      after.fields("itemRefs").asInstanceOf[JsArray].elements should have length 0

  test("stream items ids ordered by COALESCE(published, inserted_at) desc"):
    val (route, ds) = routeWithDataSource("greader_stream_order")
    Post("/rest/user/initialSetup", HttpEntity(ContentTypes.`application/json`, """{"name":"u3d","password":"webpass123","email":"a@b.c"}""")) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val u3dId = userIdByName(ds, "u3d")
    val tNewerPub = java.time.Instant.now.minusSeconds(120)
    val tOldPub = java.time.Instant.now.minusSeconds(7L * 24 * 3600)
    val tInsertOld = java.time.Instant.now.minusSeconds(7L * 24 * 3600)
    val tInsert30s = java.time.Instant.now.minusSeconds(30)
    val tInsert60s = java.time.Instant.now.minusSeconds(60)
    Using.resource(ds.getConnection): c =>
      val feedId = ResourceId.newId()
      Using.resource(
        c.prepareStatement("INSERT INTO feed (id, rss_url, title, error_count) VALUES (?, ?, ?, 0)")
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "https://example.com/ord.xml")
        st.setString(3, "Ord")
        val _ = st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (id, user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, NULL, ?, 0)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, ResourceId.newId())
        ResourceId.setUuid(st, 2, u3dId)
        ResourceId.setUuid(st, 3, feedId)
        st.setString(4, "Ord")
        val _ = st.executeUpdate()
      def insEntry(guid: String, title: String, pub: Option[java.time.Instant], insAt: java.time.Instant): Unit =
        val eId = Using.resource(
          c.prepareStatement(
            "INSERT INTO feed_entry (feed_id, guid, url, published, inserted_at) VALUES (?, ?, ?, ?, ?)",
            Statement.RETURN_GENERATED_KEYS
          )
        ): st =>
          ResourceId.setUuid(st, 1, feedId)
          st.setString(2, guid)
          st.setString(3, s"https://example.com/ord/$guid")
          pub match
            case None => st.setNull(4, java.sql.Types.TIMESTAMP)
            case Some(p) => st.setTimestamp(4, java.sql.Timestamp.from(p))
          st.setTimestamp(5, java.sql.Timestamp.from(insAt))
          st.executeUpdate()
          Using.resource(st.getGeneratedKeys): k =>
            k.next()
            k.getLong(1)
        Using.resource(
          c.prepareStatement("INSERT INTO feed_entry_content (entry_id, title, content) VALUES (?, ?, ?)")
        ): st =>
          st.setLong(1, eId)
          st.setString(2, title)
          st.setString(3, "x")
          val _ = st.executeUpdate()
      insEntry("g-slow", "slow", Some(tOldPub), tInsert30s)
      insEntry("g-mid", "mid", Some(tNewerPub), tInsertOld)
      insEntry("g-fast", "fast", None, tInsert60s)
      c.commit()
    val web = BasicHttpCredentials("u3d", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=u3d&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    val rl = GReaderService.ReadingListStream
    var itemRefs: Vector[JsValue] = Vector.empty
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=1000&s=$rl"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      itemRefs = responseAs[String].parseJson.asJsObject.fields("itemRefs").asInstanceOf[JsArray].elements
      itemRefs should have length 3
    var tokOrd = ""
    Get("/api/greader.php/reader/api/0/token") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      tokOrd = responseAs[String].trim
    val ids = itemRefs.map(_.asJsObject.fields("id").asInstanceOf[JsString].value.toLong)
    val iParams = ids.map(id => s"i=${java.net.URLEncoder.encode(s"tag:google.com,2005:reader/item/${java.lang.Long.toHexString(id)}", "UTF-8")}").mkString("&")
    val form = s"T=${java.net.URLEncoder.encode(tokOrd, "UTF-8")}&output=json&$iParams"
    Post(
      "/api/greader.php/reader/api/0/stream/items/contents",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, form)
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val items = responseAs[String].parseJson.asJsObject.fields("items").asInstanceOf[JsArray].elements
      items.map(_.asJsObject.fields("title").asInstanceOf[JsString].value) shouldBe List("fast", "mid", "slow")

  test("subscription quickadd accepts quickadd query parameter like NetNewsWire"):
    val route = routeWithDs("greader_quickadd_query")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"qa","password":"webpass123","email":"qa@ex"}""")
    ) ~>
      route ~> check:
      status shouldBe StatusCodes.OK
    val web = BasicHttpCredentials("qa", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=qa&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String]
          .linesIterator
          .find(_.startsWith("Auth="))
          .getOrElse(fail("no Auth"))
          .stripPrefix("Auth=")
          .trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    var tok = ""
    Get("/api/greader.php/reader/api/0/token") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      tok = responseAs[String].trim
      tok.length shouldBe GReaderSessionStore.actionTokenWireLength
    val server = MockWebServer()
    val rssXml =
      """<?xml version="1.0"?><rss version="2.0"><channel><title>Q</title>
        |<item><title>Iq</title><link>http://qa</link><guid>gq</guid></item></channel></rss>""".stripMargin
    server.enqueue(MockResponse().setBody(rssXml).addHeader("Content-Type", "application/rss+xml"))
    server.start()
    try
      val feedUrl = server.url("/quick.xml").toString
      val qEnc = java.net.URLEncoder.encode(feedUrl, "UTF-8")
      val body = s"T=${java.net.URLEncoder.encode(tok, "UTF-8")}"
      Post(
        s"/api/greader.php/reader/api/0/subscription/quickadd?quickadd=$qEnc",
        HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, body)
      ) ~> addHeader(authH) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val j = responseAs[String].parseJson.asJsObject
        j.fields("numResults").asInstanceOf[JsNumber].value.toInt shouldBe 1
        val sid = j.fields("streamId").asInstanceOf[JsString].value
        sid should startWith("feed/")
        ResourceId.parse(sid.stripPrefix("feed/")).map(_.version()) shouldBe Some(7)
      Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
        addHeader(authH) ~> route ~> check:
        status shouldBe StatusCodes.OK
        val subs = responseAs[String].parseJson.asJsObject.fields("subscriptions").asInstanceOf[JsArray].elements
        subs should have length 1
        subs.head.asJsObject.fields("title").asInstanceOf[JsString].value shouldBe "Q"
    finally server.shutdown()

  test("GoogleLogin auth value with slash is rejected by strict HTTP Authorization parse"):
    HttpHeader.parse("authorization", "GoogleLogin auth=testuser/notokenchars") match
      case HttpHeader.ParsingResult.Error(_) =>
      case HttpHeader.ParsingResult.Ok(_, err :: _) if err.summary.contains("Invalid input '/'") =>
      case ok =>
        fail(s"expected fatal or non-fatal parse failure for '/' in token, got $ok")

  test("all action-token protected POST endpoints reject missing or invalid T with 401"):
    val route = routeWithDs("greader_action_token_guard")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"toku","password":"webpass123","email":"tok@ex"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val web = BasicHttpCredentials("toku", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=toku&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String]
          .linesIterator
          .find(_.startsWith("Auth="))
          .getOrElse(fail("no Auth"))
          .stripPrefix("Auth=")
          .trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    val protectedPaths = List(
      "/api/greader.php/reader/api/0/stream/items/contents",
      "/api/greader.php/reader/api/0/edit-tag",
      "/api/greader.php/reader/api/0/mark-all-as-read",
      "/api/greader.php/reader/api/0/subscription/quickadd",
      "/api/greader.php/reader/api/0/subscription/edit",
      "/api/greader.php/reader/api/0/rename-tag",
      "/api/greader.php/reader/api/0/disable-tag"
    )
    for path <- protectedPaths do
      for body <- List("", "T=invalid-token") do
        Post(path, HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, body)) ~>
          addHeader(authH) ~> route ~> check:
          withClue(s"path=$path body=$body"):
            status shouldBe StatusCodes.Unauthorized
            responseAs[String] shouldBe "Unauthorized"

  test("edit-tag, subscription/edit, rename-tag, and disable-tag return 200 OK with valid action token"):
    val (route, ds) = routeWithDataSource("greader_valid_mutations")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"mut","password":"webpass123","email":"mut@ex"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val subId = insertFeedWithUnreadEntry(ds, userIdByName(ds, "mut"))
    val web = BasicHttpCredentials("mut", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=mut&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal =
        responseAs[String]
          .linesIterator
          .find(_.startsWith("Auth="))
          .getOrElse(fail("no Auth"))
          .stripPrefix("Auth=")
          .trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    var statusId = 0L
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=10&s=${GReaderService.ReadingListStream}"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val refs = responseAs[String].parseJson.asJsObject.fields("itemRefs").asInstanceOf[JsArray].elements
      refs should have length 1
      statusId = refs.head.asJsObject.fields("id").asInstanceOf[JsString].value.toLong
    var tok = ""
    Get("/api/greader.php/reader/api/0/token") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      tok = responseAs[String].trim
    val tEnc = java.net.URLEncoder.encode(tok, "UTF-8")
    val itemEnc = java.net.URLEncoder.encode(
      s"tag:google.com,2005:reader/item/${java.lang.Long.toHexString(statusId)}",
      "UTF-8"
    )
    val readEnc = java.net.URLEncoder.encode(GReaderService.ReadStateStream, "UTF-8")

    Post(
      "/api/greader.php/reader/api/0/edit-tag",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&i=$itemEnc&a=$readEnc")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK

    Get("/api/greader.php/reader/api/0/unread-count?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String].parseJson.asJsObject.fields("max").asInstanceOf[JsNumber].value.toInt shouldBe 0

    val techStreamEnc = java.net.URLEncoder.encode(GReaderService.labelStreamId("Tech"), "UTF-8")
    Post(
      "/api/greader.php/reader/api/0/subscription/edit",
      HttpEntity(
        ContentTypes.`application/x-www-form-urlencoded`,
        s"T=$tEnc&ac=edit&s=feed%2F$subId&t=RenamedSub&a=$techStreamEnc"
      )
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK

    val engStreamEnc = java.net.URLEncoder.encode(GReaderService.labelStreamId("Engineering"), "UTF-8")
    Post(
      "/api/greader.php/reader/api/0/rename-tag",
      HttpEntity(
        ContentTypes.`application/x-www-form-urlencoded`,
        s"T=$tEnc&s=$techStreamEnc&dest=$engStreamEnc"
      )
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK

    Get("/api/greader.php/reader/api/0/tag/list?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val tagIds = responseAs[String].parseJson.asJsObject
        .fields("tags")
        .asInstanceOf[JsArray]
        .elements
        .map(_.asJsObject.fields("id").asInstanceOf[JsString].value)
      tagIds should contain(GReaderService.labelStreamId("Engineering"))
      tagIds should not contain GReaderService.labelStreamId("Tech")

    Post(
      "/api/greader.php/reader/api/0/disable-tag",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&s=$engStreamEnc")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK

    Get("/api/greader.php/reader/api/0/tag/list?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val tagIds = responseAs[String].parseJson.asJsObject
        .fields("tags")
        .asInstanceOf[JsArray]
        .elements
        .map(_.asJsObject.fields("id").asInstanceOf[JsString].value)
      tagIds should not contain GReaderService.labelStreamId("Engineering")

  test("edit-tag handles multiple a/r tags, idempotent missing IDs, state categories, and mark-all-as-read"):
    val (route, ds) = routeWithDataSource("greader_multi_tag_and_mark_all")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"syncu","password":"webpass123","email":"s@ex"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val userId = userIdByName(ds, "syncu")
    val subId = insertFeedWithUnreadEntry(ds, userId)
    val web = BasicHttpCredentials("syncu", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=syncu&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal = responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")
    var statusId = 0L
    Get(
      s"/api/greader.php/reader/api/0/stream/items/ids?output=json&n=10&s=${GReaderService.ReadingListStream}"
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val refs = responseAs[String].parseJson.asJsObject.fields("itemRefs").asInstanceOf[JsArray].elements
      refs should have length 1
      statusId = refs.head.asJsObject.fields("id").asInstanceOf[JsString].value.toLong
    var tok = ""
    Get("/api/greader.php/reader/api/0/token") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      tok = responseAs[String].trim
    val tEnc = java.net.URLEncoder.encode(tok, "UTF-8")
    val itemEnc = java.net.URLEncoder.encode(f"tag:google.com,2005:reader/item/$statusId%016x", "UTF-8")
    val missingItemEnc = java.net.URLEncoder.encode("tag:google.com,2005:reader/item/00000000000f423f", "UTF-8")
    val readEnc = java.net.URLEncoder.encode(GReaderService.ReadStateStream, "UTF-8")
    val starEnc = java.net.URLEncoder.encode(GReaderService.StarredStream, "UTF-8")

    // Apply both read and starred in a single edit-tag request
    Post(
      "/api/greader.php/reader/api/0/edit-tag",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&i=$itemEnc&a=$readEnc&a=$starEnc")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String] shouldBe "OK"

    // stream/items/contents includes read and starred state categories and 16-char hex ID
    Post(
      "/api/greader.php/reader/api/0/stream/items/contents",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&output=json&i=$itemEnc")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val item = responseAs[String].parseJson.asJsObject.fields("items").asInstanceOf[JsArray].elements.head.asJsObject
      item.fields("id").asInstanceOf[JsString].value shouldBe f"tag:google.com,2005:reader/item/$statusId%016x"
      val cats = item.fields("categories").asInstanceOf[JsArray].elements.map(_.asInstanceOf[JsString].value)
      cats should contain(GReaderService.ReadStateStream)
      cats should contain(GReaderService.StarredStream)

    // Unmatched/deleted status ID is idempotently acknowledged with 200 OK
    Post(
      "/api/greader.php/reader/api/0/edit-tag",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&i=$missingItemEnc&a=$readEnc")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String] shouldBe "OK"

    // Mark unread again, then mark-all-as-read for the feed stream
    Post(
      "/api/greader.php/reader/api/0/edit-tag",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&i=$itemEnc&r=$readEnc")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK

    Get("/api/greader.php/reader/api/0/unread-count?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String].parseJson.asJsObject.fields("max").asInstanceOf[JsNumber].value.toInt shouldBe 1

    val feedStreamEnc = java.net.URLEncoder.encode(s"feed/$subId", "UTF-8")
    val futureTsUsec = (System.currentTimeMillis() + 60_000L) * 1000L
    Post(
      "/api/greader.php/reader/api/0/mark-all-as-read",
      HttpEntity(ContentTypes.`application/x-www-form-urlencoded`, s"T=$tEnc&s=$feedStreamEnc&ts=$futureTsUsec")
    ) ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String] shouldBe "OK"

    Get("/api/greader.php/reader/api/0/unread-count?output=json") ~> addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[String].parseJson.asJsObject.fields("max").asInstanceOf[JsNumber].value.toInt shouldBe 0

  test("subscription list normalizes feed-only or missing htmlUrl to site origin root for favicon discovery"):
    GReaderService.resolveHtmlUrl(
      Some("https://unhwildcats.com/rss/"),
      "https://unhwildcats.com/api/v2/rss/xml"
    ) shouldBe "https://unhwildcats.com/"
    GReaderService.resolveHtmlUrl(
      Some("https://example.com/feed.xml"),
      "https://example.com/feed.xml"
    ) shouldBe "https://example.com/"
    GReaderService.resolveHtmlUrl(
      None,
      "https://example.com/api/v2/rss/xml"
    ) shouldBe "https://example.com/"
    GReaderService.resolveHtmlUrl(
      Some("https://www.nhpr.org/latest-from-nhpr-rss"),
      "https://www.nhpr.org/latest-from-nhpr-rss.rss"
    ) shouldBe "https://www.nhpr.org/latest-from-nhpr-rss"
    GReaderService.resolveHtmlUrl(
      Some("https://example.com/blog"),
      "https://example.com/blog/feed"
    ) shouldBe "https://example.com/blog"

    val (route, ds) = routeWithDataSource("greader_html_url_norm")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"hnorm","password":"webpass123","email":"h@ex"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val web = BasicHttpCredentials("hnorm", "webpass123")
    var apiPass = ""
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"webpass123","generateReaderApiPassword":true}"""
      )
    ) ~> addCredentials(web) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiPass = responseAs[String].parseJson.convertTo[ProfileSaveResponse].readerApiPassword.getOrElse(
        fail("expected generated reader API password")
      )
    var authVal = ""
    Get(s"/api/greader.php/accounts/ClientLogin?Email=hnorm&Passwd=$apiPass") ~> route ~> check:
      status shouldBe StatusCodes.OK
      authVal = responseAs[String].linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth")).stripPrefix("Auth=").trim
    val authH = RawHeader("Authorization", s"GoogleLogin auth=$authVal")

    val userId = userIdByName(ds, "hnorm")
    Using.resource(ds.getConnection): c =>
      val feedId = ResourceId.newId()
      Using.resource(
        c.prepareStatement("INSERT INTO feed (id, rss_url, title, link, error_count) VALUES (?, ?, ?, ?, 0)")
      ): st =>
        ResourceId.setUuid(st, 1, feedId)
        st.setString(2, "https://unhwildcats.com/api/v2/rss/xml")
        st.setString(3, "UNH Athletics")
        st.setString(4, "https://unhwildcats.com/rss/")
        val _ = st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (id, user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, NULL, ?, 0)""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, ResourceId.newId())
        ResourceId.setUuid(st, 2, userId)
        ResourceId.setUuid(st, 3, feedId)
        st.setString(4, "UNH Athletics")
        val _ = st.executeUpdate()
      c.commit()

    Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
      addHeader(authH) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val subs = responseAs[String].parseJson.asJsObject.fields("subscriptions").asInstanceOf[JsArray].elements
      subs should have length 1
      subs.head.asJsObject.fields("htmlUrl").asInstanceOf[JsString].value shouldBe "https://unhwildcats.com/"
