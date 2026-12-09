package press.backend

import com.typesafe.config.ConfigFactory
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.BasicHttpCredentials
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.JsonFormats.given
import press.backend.api.PressRoutes
import press.backend.api.dto.ApiError
import press.backend.api.dto.Settings
import press.backend.api.dto.UserModel
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import spray.json.*

@RunWith(classOf[JUnitRunner])
final class UserAuthRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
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

  test("initial setup then settings round-trip with basic auth"):
    val (route, _) = routeWithDs("press_user_routes_a")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    Get("/rest/user/profile") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val user = responseAs[UserModel]
      user.name shouldBe "admin"
      user.admin shouldBe true
    Get("/rest/user/settings") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val s = responseAs[Settings]
      s.readingMode shouldBe "UNREAD"
      s.previewAutoReadDelaySeconds shouldBe 2
      s.previewMaxChars shouldBe 2000
      s.previewIncludeImages shouldBe true
      val updated = s.copy(
        readingMode = "UNREAD",
        showRead = false,
        previewAutoReadDelaySeconds = 5,
        previewMaxChars = 2500,
        previewIncludeImages = false
      )
      Post(
        "/rest/user/settings",
        HttpEntity(ContentTypes.`application/json`, updated.toJson.compactPrint)
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/user/settings") ~> addCredentials(creds) ~> route ~> check:
        val saved = responseAs[Settings]
        saved.readingMode shouldBe "UNREAD"
        saved.previewAutoReadDelaySeconds shouldBe 5
        saved.previewMaxChars shouldBe 2500
        saved.previewIncludeImages shouldBe false

  test("registration and api key header auth"):
    val (route, _) = routeWithDs("press_user_routes_b")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/user/register",
      HttpEntity(ContentTypes.`application/json`, """{"name":"u2","password":"secret12","email":"u2@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val userCreds = BasicHttpCredentials("u2", "secret12")
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"secret12","newApiKey":true}"""
      )
    ) ~> addCredentials(userCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    var apiKey = ""
    Get("/rest/user/profile") ~> addCredentials(userCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiKey = responseAs[UserModel].apiKey.getOrElse(fail("expected api key"))
    Get("/rest/user/settings") ~> addHeader(RawHeader("X-Press-Api-Key", apiKey)) ~> route ~> check:
      status shouldBe StatusCodes.OK

  test("settings save rejects previewAutoReadDelaySeconds below minimum with validation code"):
    val (route, _) = routeWithDs("press_user_routes_c")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    Get("/rest/user/settings") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val s = responseAs[Settings]
      val invalid = s.copy(previewAutoReadDelaySeconds = 0)
      Post(
        "/rest/user/settings",
        HttpEntity(ContentTypes.`application/json`, invalid.toJson.compactPrint)
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.BadRequest
        val body = responseAs[press.backend.api.dto.ApiError]
        body.code shouldBe Some("VALIDATION")
        body.error should include("previewAutoReadDelaySeconds")

  test("settings save rejects previewMaxChars below minimum with validation code"):
    val (route, _) = routeWithDs("press_user_routes_d")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    Get("/rest/user/settings") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val s = responseAs[Settings]
      val invalid = s.copy(previewMaxChars = 10)
      Post(
        "/rest/user/settings",
        HttpEntity(ContentTypes.`application/json`, invalid.toJson.compactPrint)
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.BadRequest
        val body = responseAs[press.backend.api.dto.ApiError]
        body.code shouldBe Some("VALIDATION")
        body.error should include("previewMaxChars")

  test("password change required blocks settings but allows profile with basic auth"):
    val (route, _) = routeWithDs("press_user_pwd_gate")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"adm","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/user/register",
      HttpEntity(ContentTypes.`application/json`, """{"name":"tmp","password":"secret12","email":"t@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val adm = BasicHttpCredentials("adm", "secret12")
    var uid = ""
    Get("/rest/admin/user/getAll") ~> addCredentials(adm) ~> route ~> check:
      uid = responseAs[List[UserModel]].find(_.name == "tmp").map(_.id).getOrElse(fail("tmp"))
    Post(
      "/rest/admin/user/save",
      HttpEntity(
        ContentTypes.`application/json`,
        s"""{"id":"$uid","name":"tmp","email":"t@b.c","enabled":true,"admin":false,"expirePassword":true}"""
      )
    ) ~> addCredentials(adm) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val u = BasicHttpCredentials("tmp", "secret12")
    Get("/rest/user/settings") ~> addCredentials(u) ~> route ~> check:
      status shouldBe StatusCodes.Forbidden
      responseAs[ApiError].code shouldBe Some("PASSWORD_MUST_CHANGE")

  test("settings save returns unauthorized without credentials for preview settings payload"):
    val (route, _) = routeWithDs("press_user_routes_e")
    val body =
      """{"readingMode":"ALL","readingOrder":"DESC","showRead":true,
        |"previewAutoReadDelaySeconds":2,"previewMaxChars":2000,"previewIncludeImages":true,
        |"sharingSettings":{"email":false,"gmail":false,"facebook":false,"twitter":false,"tumblr":false,"pocket":false,"instapaper":false,"buffer":false},
        |"scrollMarks":true,"customCss":null,"customJs":null,"language":null,"scrollSpeed":null,
        |"scrollMode":null,"entriesToKeepOnTopWhenScrolling":null,"starIconDisplayMode":null,
        |"externalLinkIconDisplayMode":null,"markAllAsReadConfirmation":false,"markAllAsReadNavigateToNextUnread":false,
        |"customContextMenu":false,"mobileFooter":false,"unreadCountTitle":false,"unreadCountFavicon":false,
        |"disablePullToRefresh":false,"primaryColor":null}""".stripMargin
    Post("/rest/user/settings", HttpEntity(ContentTypes.`application/json`, body)) ~> route ~> check:
      status shouldBe StatusCodes.Unauthorized

  test("delete account forbidden for last admin"):
    val (route, _) = routeWithDs("press_user_delete_admin")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    Post("/rest/user/profile/deleteAccount") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.Forbidden

  test("delete account succeeds for non-admin when another admin exists"):
    val (route, _) = routeWithDs("press_user_delete_ok")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/user/register",
      HttpEntity(ContentTypes.`application/json`, """{"name":"u2","password":"secret12","email":"u2@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val u2 = BasicHttpCredentials("u2", "secret12")
    Post("/rest/user/profile/deleteAccount") ~> addCredentials(u2) ~> route ~> check:
      status shouldBe StatusCodes.OK
