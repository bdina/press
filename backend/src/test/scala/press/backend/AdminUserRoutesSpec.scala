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
import press.backend.api.dto.AdminMetricsSnapshot
import press.backend.api.dto.ApiError
import press.backend.api.dto.UserModel
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.repository.jdbc.ResourceId
import spray.json.*

import java.util.UUID

@RunWith(classOf[JUnitRunner])
final class AdminUserRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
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

  test("admin user routes require admin; save, get, getAll, delete, metrics"):
    val (route, _) = routeWithDs("press_admin_routes")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/user/register",
      HttpEntity(ContentTypes.`application/json`, """{"name":"plain","password":"secret12","email":"p@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val plainCreds = BasicHttpCredentials("plain", "secret12")
    Get("/rest/admin/user/getAll") ~> addCredentials(plainCreds) ~> route ~> check:
      status shouldBe StatusCodes.Forbidden
    val adminCreds = BasicHttpCredentials("admin", "secret12")
    var adminId = ""
    Get("/rest/admin/user/getAll") ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val users = responseAs[List[UserModel]]
      users.size shouldBe 2
      adminId = users.find(_.name == "admin").map(_.id).getOrElse(fail("admin missing"))
      val parsedAdmin = ResourceId.parse(adminId).getOrElse(fail("expected UUID for admin"))
      parsedAdmin.version() shouldBe 7
      parsedAdmin.variant() shouldBe 2
    var bobId = ""
    Post(
      "/rest/admin/user/save",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"name":"bob","password":"secret12","email":"bob@b.c","enabled":true,"admin":false}"""
      )
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val bobUuid = responseAs[UUID]
      bobUuid.version() shouldBe 7
      bobUuid.variant() shouldBe 2
      bobId = bobUuid.toString
    Get(s"/rest/admin/user/get/$bobId") ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[UserModel].name shouldBe "bob"
    Get("/rest/admin/user/get/not-a-uuid") ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
    Get("/rest/admin/metrics") ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[AdminMetricsSnapshot].users should be >= 3L
    Post(
      "/rest/admin/user/save",
      HttpEntity(
        ContentTypes.`application/json`,
        s"""{"id":"$adminId","name":"admin","email":"a@b.c","enabled":true,"admin":false}"""
      )
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.Forbidden
    Post(
      "/rest/admin/user/save",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"id":"not-a-uuid","name":"bad","email":"bad@b.c","enabled":true,"admin":false}"""
      )
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
    Post(
      "/rest/admin/user/delete",
      HttpEntity(ContentTypes.`application/json`, """{"id":"123"}""")
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.BadRequest
    Post(
      "/rest/admin/user/delete",
      HttpEntity(ContentTypes.`application/json`, s"""{"id":"$bobId"}""")
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK

  test("admin save with password resets user credentials"):
    val (route, _) = routeWithDs("press_admin_password_reset")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"adm2","password":"secret12","email":"a2@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/user/register",
      HttpEntity(ContentTypes.`application/json`, """{"name":"pat","password":"secret12","email":"pat@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val adminCreds = BasicHttpCredentials("adm2", "secret12")
    var patId = ""
    Get("/rest/admin/user/getAll") ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val users = responseAs[List[UserModel]]
      patId = users.find(_.name == "pat").map(_.id).getOrElse(fail("pat missing"))
    Post(
      "/rest/admin/user/save",
      HttpEntity(
        ContentTypes.`application/json`,
        s"""{"id":"$patId","name":"pat","email":"pat@b.c","password":"freshpass99","enabled":true,"admin":false}"""
      )
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/user/settings") ~> addCredentials(BasicHttpCredentials("pat", "secret12")) ~> route ~> check:
      status shouldBe StatusCodes.Unauthorized
    Get("/rest/user/settings") ~> addCredentials(BasicHttpCredentials("pat", "freshpass99")) ~> route ~> check:
      status shouldBe StatusCodes.OK

  test("admin can require password change; profile works until password updated"):
    val (route, _) = routeWithDs("press_admin_expire_pw")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"root","password":"secret12","email":"r@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Post(
      "/rest/user/register",
      HttpEntity(ContentTypes.`application/json`, """{"name":"leo","password":"secret12","email":"leo@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val adminCreds = BasicHttpCredentials("root", "secret12")
    var leoId = ""
    Get("/rest/admin/user/getAll") ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val users = responseAs[List[UserModel]]
      leoId = users.find(_.name == "leo").map(_.id).getOrElse(fail("leo missing"))
    Post(
      "/rest/admin/user/save",
      HttpEntity(
        ContentTypes.`application/json`,
        s"""{"id":"$leoId","name":"leo","email":"leo@b.c","enabled":true,"admin":false,"expirePassword":true}"""
      )
    ) ~> addCredentials(adminCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val leoCreds = BasicHttpCredentials("leo", "secret12")
    Get("/rest/user/profile") ~> addCredentials(leoCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[UserModel].passwordChangeRequired shouldBe true
    Get("/rest/user/settings") ~> addCredentials(leoCreds) ~> route ~> check:
      status shouldBe StatusCodes.Forbidden
      responseAs[ApiError].code shouldBe Some("PASSWORD_MUST_CHANGE")
    Post(
      "/rest/user/profile",
      HttpEntity(
        ContentTypes.`application/json`,
        """{"currentPassword":"secret12","newPassword":"freshpass99"}"""
      )
    ) ~> addCredentials(leoCreds) ~> route ~> check:
      status shouldBe StatusCodes.OK
    Get("/rest/user/profile") ~> addCredentials(BasicHttpCredentials("leo", "freshpass99")) ~> route ~> check:
      status shouldBe StatusCodes.OK
      responseAs[UserModel].passwordChangeRequired shouldBe false
    Get("/rest/user/settings") ~> addCredentials(BasicHttpCredentials("leo", "freshpass99")) ~> route ~> check:
      status shouldBe StatusCodes.OK

  test("admin metrics returns scalarometer telemetry in JSON and logfmt, enforces auth, and validates format"):
    val cfg = AppConfig(
      ConfigFactory
        .parseString("""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:press_admin_metrics_telemetry;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        metrics {
          enabled = true
          log-interval = 0s
          log-format = "logfmt"
          log-reset = true
          histogram-max-snapshots = 64
          jmx-enabled = false
        }
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    val metrics = press.backend.metrics.PressMetrics.init(cfg.metrics)
    val _ = press.backend.cache.PressCache.init(cfg.cache, metrics)
    val cacheScope = metrics.registerCacheSizeGauges(
      entryContentSize = () => press.backend.cache.PressCache.current.entryContent.size,
      entryGuidSize = () => press.backend.cache.PressCache.current.entryGuid.size,
      feedHttpStateSize = () => press.backend.cache.PressCache.current.feedHttpState.size,
      userSettingsSize = () => press.backend.cache.PressCache.current.userSettings.size,
      categoryTreeSize = () => press.backend.cache.PressCache.current.categoryTree.size,
      authBasicSize = () => press.backend.cache.PressCache.current.userAuthBasic.size,
      authApiKeySize = () => press.backend.cache.PressCache.current.userAuthApiKey.size
    )
    val dbScope = metrics.registerDataSourceGauges(ds)
    val rtScope = metrics.registerRuntimeGauges()
    try
      val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system), metrics)
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"adm","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Post(
        "/rest/user/register",
        HttpEntity(ContentTypes.`application/json`, """{"name":"usr","password":"secret12","email":"u@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/server/get") ~> route ~> check:
        status shouldBe StatusCodes.OK

      // Unauthenticated -> 401; non-admin -> 403
      Get("/rest/admin/metrics") ~> route ~> check:
        status shouldBe StatusCodes.Unauthorized
      Get("/rest/admin/metrics") ~> addCredentials(BasicHttpCredentials("usr", "secret12")) ~> route ~> check:
        status shouldBe StatusCodes.Forbidden

      val adminCreds = BasicHttpCredentials("adm", "secret12")
      Get("/rest/user/settings") ~> addCredentials(adminCreds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/admin/metrics") ~> addCredentials(adminCreds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        header("Cache-Control").map(_.value) shouldBe Some("no-store")
        header("X-Content-Type-Options").map(_.value) shouldBe Some("nosniff")
        val raw = responseAs[String]
        val obj = raw.parseJson.asJsObject
        obj.fields("users").convertTo[Long] shouldBe 2L
        obj.fields("feeds").convertTo[Long] shouldBe 0L
        val mObj = obj.fields("metrics").asJsObject
        mObj.fields("http.requests.total").convertTo[Long] should be >= 2L
        mObj.fields("http.healthcheck.requests").convertTo[Long] should be >= 1L
        mObj.fields("auth.success.basic").convertTo[Long] should be >= 1L
        mObj.fields("cache.auth_basic.size").convertTo[Int] should be >= 1
        mObj.fields("cache.user_settings.size").convertTo[Int] should be >= 1
        mObj.fields.contains("db.pool.total") shouldBe true
        mObj.fields.contains("runtime.uptime.seconds") shouldBe true
        // Backward compatible with AdminMetricsSnapshot
        raw.parseJson.convertTo[AdminMetricsSnapshot].users shouldBe 2L

      Get("/rest/admin/metrics?format=logfmt") ~> addCredentials(adminCreds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        contentType shouldBe ContentTypes.`text/plain(UTF-8)`
        header("Cache-Control").map(_.value) shouldBe Some("no-store")
        val body = responseAs[String]
        body should startWith("users=2 feeds=0 ")
        body should include("http.requests.total=")

      Get("/rest/admin/metrics?format=xml") ~> addCredentials(adminCreds) ~> route ~> check:
        status shouldBe StatusCodes.BadRequest
    finally
      cacheScope.close()
      dbScope.close()
      rtScope.close()
