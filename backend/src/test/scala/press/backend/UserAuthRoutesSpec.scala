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
import press.backend.api.dto.Settings
import press.backend.api.dto.UserModel
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import spray.json.*

@RunWith(classOf[JUnitRunner])
final class UserAuthRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:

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
    (PressRoutes.build(ds, cfg), ds)

  test("initial setup then settings round-trip with basic auth"):
    val (route, _) = routeWithDs("press_user_routes_a")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    Get("/rest/user/settings") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      val s = responseAs[Settings]
      s.readingMode shouldBe "ALL"
      val updated = s.copy(readingMode = "UNREAD", showRead = false)
      Post(
        "/rest/user/settings",
        HttpEntity(ContentTypes.`application/json`, updated.toJson.compactPrint)
      ) ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
      Get("/rest/user/settings") ~> addCredentials(creds) ~> route ~> check:
        responseAs[Settings].readingMode shouldBe "UNREAD"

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
