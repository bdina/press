package press.backend

import com.typesafe.config.ConfigFactory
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
import press.backend.api.dto.Category
import press.backend.api.dto.Entries
import press.backend.api.dto.UnreadCount
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner

import java.sql.Statement
import scala.util.Using

@RunWith(classOf[JUnitRunner])
final class CategoryRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  private def routeWithDs(memName: String): (Route, javax.sql.DataSource) =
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

  private def insertFeedWithEntry(ds: javax.sql.DataSource, userId: Long): Unit =
    Using.resource(ds.getConnection): c =>
      val feedId = Using.resource(
        c.prepareStatement("INSERT INTO feed (rss_url, title, error_count) VALUES (?, ?, 0)", Statement.RETURN_GENERATED_KEYS)
      ): st =>
        st.setString(1, "https://example.com/feed.xml")
        st.setString(2, "Example")
        st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      val subId = Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, NULL, ?, 0)""".stripMargin,
          Statement.RETURN_GENERATED_KEYS
        )
      ): st =>
        st.setLong(1, userId)
        st.setLong(2, feedId)
        st.setString(3, "My sub")
        st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      val entryId = Using.resource(
        c.prepareStatement(
          "INSERT INTO feed_entry (feed_id, guid, url) VALUES (?, ?, ?)",
          Statement.RETURN_GENERATED_KEYS
        )
      ): st =>
        st.setLong(1, feedId)
        st.setString(2, "guid-1")
        st.setString(3, "https://example.com/p/1")
        st.executeUpdate()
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
        st.executeUpdate()
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
            |VALUES (?, ?, ?, FALSE, FALSE)""".stripMargin
        )
      ): st =>
        st.setLong(1, userId)
        st.setLong(2, subId)
        st.setLong(3, entryId)
        st.executeUpdate()
      (c.commit(): Unit)
    press.backend.cache.PressCache.current.invalidateUnreadStats(userId)

  private def insertFeedSubscriptionInCategory(ds: javax.sql.DataSource, userId: Long, categoryId: Long): Unit =
    Using.resource(ds.getConnection): c =>
      val feedId = Using.resource(
        c.prepareStatement("INSERT INTO feed (rss_url, title, error_count) VALUES (?, ?, 0)", Statement.RETURN_GENERATED_KEYS)
      ): st =>
        st.setString(1, "https://cat.example.com/feed.xml")
        st.setString(2, "CatFeed")
        st.executeUpdate()
        Using.resource(st.getGeneratedKeys): k =>
          k.next()
          k.getLong(1)
      Using.resource(
        c.prepareStatement(
          """INSERT INTO feed_subscription (user_id, feed_id, category_id, title, position)
            |VALUES (?, ?, ?, ?, 0)""".stripMargin
        )
      ): st =>
        st.setLong(1, userId)
        st.setLong(2, feedId)
        st.setLong(3, categoryId)
        st.setString(4, "In folder")
        st.executeUpdate()
      c.commit()

  test("category tree, add folder, entries, unreadCount, mark"):
    val (route, ds) = routeWithDs("press_cat_routes_a")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val tree = responseAs[Category]
      tree.id shouldBe "all"
      tree.name shouldBe "Press"
      tree.children shouldBe empty
      tree.feeds shouldBe empty
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"Folder A"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val folderId = responseAs[Long]
      folderId should be > 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      val t2 = responseAs[Category]
      t2.children should have length 1
      t2.children.head.name shouldBe "Folder A"
    insertFeedWithEntry(ds, 1L)
    Get("/rest/category/entries?id=all&readType=ALL") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val ent = responseAs[Entries]
      ent.entries should have length 1
      ent.entries.head.read shouldBe false
    Get("/rest/category/unreadCount") ~> addCredentials(creds) ~> route ~> check:
      val uc = responseAs[List[UnreadCount]]
      uc.exists(_.unreadCount == 1) shouldBe true
    Post(
      "/rest/category/mark",
      HttpEntity(ContentTypes.`application/json`, """{"id":"all","read":true}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/entries?id=all&readType=UNREAD") ~> addCredentials(creds) ~> route ~> check:
      responseAs[Entries].entries shouldBe empty

  test("category tree root name follows user settings"):
    val (route, _) = routeWithDs("press_cat_tree_root_label")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"trl","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("trl", "secret12")
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      responseAs[Category].name shouldBe "Press"
    Post(
      "/rest/user/settings",
      HttpEntity(ContentTypes.`application/json`, """{"treeRootLabel":"MyFeeds"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      responseAs[Category].name shouldBe "MyFeeds"

  test("unknown category id returns 404 for entries"):
    val (route, _) = routeWithDs("press_cat_routes_b")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"u","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/entries?id=99999") ~> addCredentials(BasicHttpCredentials("u", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.NotFound

  test("unknown category id returns 404 for mark"):
    val (route, _) = routeWithDs("press_cat_routes_c")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"u2","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/mark",
      HttpEntity(ContentTypes.`application/json`, """{"id":"99999","read":true}""")
    ) ~> addCredentials(BasicHttpCredentials("u2", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.NotFound

  test("category entries respects order parameter ASC and DESC"):
    val (route, ds) = routeWithDs("press_cat_routes_d")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"u3","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    insertFeedWithEntry(ds, 1L)
    Get("/rest/category/entries?id=all&readType=ALL&order=DESC") ~>
      addCredentials(BasicHttpCredentials("u3", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[Entries].entries should not be empty
    Get("/rest/category/entries?id=all&readType=ALL&order=ASC") ~>
      addCredentials(BasicHttpCredentials("u3", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[Entries].entries should not be empty

  test("category collapse round-trip via GET tree"):
    val (route, _) = routeWithDs("press_cat_routes_collapse")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"cuser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("cuser", "secret12")
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"Collapsible"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[Long] should be > 0L
    var folderId = 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val t = responseAs[Category]
      t.children should have length 1
      t.children.head.expanded shouldBe true
      folderId = t.children.head.id.toLong
    Post(
      "/rest/category/collapse",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${folderId},"collapse":true}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val t2 = responseAs[Category]
      t2.children.head.expanded shouldBe false
    Post(
      "/rest/category/collapse",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${folderId},"collapse":false}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[Category].children.head.expanded shouldBe true

  test("category add nested under parent"):
    val (route, _) = routeWithDs("press_cat_nested_add")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"nuser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("nuser", "secret12")
    var parentFolderId = 0L
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"Parent"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      parentFolderId = responseAs[Long]
      parentFolderId should be > 0L
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, s"""{"name":"Child","parentId":"${parentFolderId}"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[Long] should be > 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      val t = responseAs[Category]
      t.children should have length 1
      t.children.head.name shouldBe "Parent"
      t.children.head.children should have length 1
      t.children.head.children.head.name shouldBe "Child"

  test("category add rejects empty name"):
    val (route, _) = routeWithDs("press_cat_add_empty")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"euser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"   "}""")
    ) ~> addCredentials(BasicHttpCredentials("euser", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
      responseAs[ApiError].code shouldBe Some("VALIDATION")

  test("category add rejects invalid parentId string"):
    val (route, _) = routeWithDs("press_cat_add_bad_parent")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"puser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"X","parentId":"not-a-number"}""")
    ) ~> addCredentials(BasicHttpCredentials("puser", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
      responseAs[ApiError].code shouldBe Some("BAD_REQUEST")

  test("category add rejects missing parent"):
    val (route, _) = routeWithDs("press_cat_add_missing_parent")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"muser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"Orphan","parentId":"99999"}""")
    ) ~> addCredentials(BasicHttpCredentials("muser", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.NotFound
      responseAs[ApiError].code shouldBe Some("NOT_FOUND")

  test("category modify renames folder"):
    val (route, _) = routeWithDs("press_cat_modify_rename")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"ruser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("ruser", "secret12")
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, """{"name":"OldName"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    var fid = 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      fid = responseAs[Category].children.head.id.toLong
    Post(
      "/rest/category/modify",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${fid},"name":"NewName"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      responseAs[Category].children.head.name shouldBe "NewName"

  test("category modify moves folder to root"):
    val (route, _) = routeWithDs("press_cat_modify_root")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"rootuser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("rootuser", "secret12")
    var rootCatPid = 0L
    Post("/rest/category/add", HttpEntity(ContentTypes.`application/json`, """{"name":"R"}""")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      rootCatPid = responseAs[Long]
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, s"""{"name":"Nested","parentId":"${rootCatPid}"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    var cid = 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      cid = responseAs[Category].children.head.children.head.id.toLong
    Post(
      "/rest/category/modify",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${cid},"parentId":""}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      val t = responseAs[Category]
      t.children.map(_.name).toSet shouldBe Set("R", "Nested")

  test("category modify rejects parent equal to self"):
    val (route, _) = routeWithDs("press_cat_modify_self")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"suser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("suser", "secret12")
    Post("/rest/category/add", HttpEntity(ContentTypes.`application/json`, """{"name":"Solo"}""")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    var id = 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      id = responseAs[Category].children.head.id.toLong
    Post(
      "/rest/category/modify",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${id},"parentId":"${id}"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
      responseAs[ApiError].code shouldBe Some("BAD_REQUEST")

  test("category modify rejects move under descendant"):
    val (route, _) = routeWithDs("press_cat_modify_cycle")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"cuser2","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("cuser2", "secret12")
    var catA = 0L
    var catB = 0L
    Post("/rest/category/add", HttpEntity(ContentTypes.`application/json`, """{"name":"A"}""")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      catA = responseAs[Long]
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, s"""{"name":"B","parentId":"${catA}"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      catB = responseAs[Long]
    Post(
      "/rest/category/modify",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${catA},"parentId":"${catB}"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
      responseAs[ApiError].code shouldBe Some("BAD_REQUEST")

  test("category modify returns 404 for unknown id"):
    val (route, _) = routeWithDs("press_cat_modify_404")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"nfuser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/modify",
      HttpEntity(ContentTypes.`application/json`, """{"id":99999,"name":"Nope"}""")
    ) ~> addCredentials(BasicHttpCredentials("nfuser", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.NotFound

  test("category delete removes empty folder"):
    val (route, _) = routeWithDs("press_cat_delete_empty")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"duser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("duser", "secret12")
    Post("/rest/category/add", HttpEntity(ContentTypes.`application/json`, """{"name":"Gone"}""")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    var id = 0L
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      id = responseAs[Category].children.head.id.toLong
    Post(
      "/rest/category/delete",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${id}}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      responseAs[Category].children shouldBe empty

  test("category delete clears subscription category_id"):
    val (route, ds) = routeWithDs("press_cat_delete_sub")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"dsuser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("dsuser", "secret12")
    var withSubCatId = 0L
    Post("/rest/category/add", HttpEntity(ContentTypes.`application/json`, """{"name":"WithSub"}""")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      withSubCatId = responseAs[Long]
    insertFeedSubscriptionInCategory(ds, 1L, withSubCatId)
    Post(
      "/rest/category/delete",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${withSubCatId}}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      val t = responseAs[Category]
      t.children shouldBe empty
      t.feeds should have length 1
      t.feeds.head.categoryId shouldBe None

  test("category delete detaches child folders to root"):
    val (route, _) = routeWithDs("press_cat_delete_detach")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"detuser","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("detuser", "secret12")
    var detachParentId = 0L
    Post("/rest/category/add", HttpEntity(ContentTypes.`application/json`, """{"name":"P"}""")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      detachParentId = responseAs[Long]
    Post(
      "/rest/category/add",
      HttpEntity(ContentTypes.`application/json`, s"""{"name":"C","parentId":"${detachParentId}"}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/delete",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":${detachParentId}}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/category/get") ~> addCredentials(creds) ~> route ~> check:
      val t = responseAs[Category]
      t.children should have length 1
      t.children.head.name shouldBe "C"

  test("category delete returns 404 for unknown id"):
    val (route, _) = routeWithDs("press_cat_delete_404")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"del404","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/category/delete",
      HttpEntity(ContentTypes.`application/json`, """{"id":99999}""")
    ) ~> addCredentials(BasicHttpCredentials("del404", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.NotFound
