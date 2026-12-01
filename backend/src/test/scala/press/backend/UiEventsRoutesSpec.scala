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
import press.backend.api.dto.UiEventsTokenResponse
import press.backend.api.dto.UserModel
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.metrics.PressMetrics

@RunWith(classOf[JUnitRunner])
final class UiEventsRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  private def routeWithDs(memName: String): Route =
    val cfg = press.backend.config.AppConfig(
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
    PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))

  test("ui events requires valid token"):
    val route = routeWithDs("press_ui_events_auth")
    Get("/rest/ui/events") ~> route ~> check:
      status shouldBe StatusCodes.Unauthorized

  test("authenticated user can mint token and connect ui events stream"):
    val route = routeWithDs("press_ui_events_connect")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    var token = ""
    Post("/rest/user/events/token", HttpEntity(ContentTypes.`application/json`, "{}")) ~>
      addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      token = responseAs[UiEventsTokenResponse].token
      token should not be empty
    Get(s"/rest/ui/events?token=$token") ~> route ~> check:
      status shouldBe StatusCodes.OK
      contentType.mediaType.value shouldBe "text/event-stream"

  test("events token minting works via X-Press-Api-Key without Basic auth and profile save revokes active tokens"):
    val route = routeWithDs("press_ui_events_apikey_revoke")
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"admin","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("admin", "secret12")
    var apiKey = ""
    Get("/rest/user/profile") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK
      apiKey = responseAs[UserModel].apiKey.getOrElse(fail("expected apiKey"))

    val statsBefore = PressMetrics.current.registry.stats(reset = false)
    val apiKeyBefore = statsBefore("auth.success.api_key").longValue()
    val basicBefore = statsBefore("auth.success.basic").longValue()
    var token = ""
    Post("/rest/user/events/token", HttpEntity(ContentTypes.`application/json`, "{}")) ~>
      addHeader(RawHeader("X-Press-Api-Key", apiKey)) ~> route ~> check:
      status shouldBe StatusCodes.OK
      token = responseAs[UiEventsTokenResponse].token
      token should not be empty

    val statsAfter = PressMetrics.current.registry.stats(reset = false)
    statsAfter("auth.success.api_key").longValue() shouldBe apiKeyBefore + 1L
    statsAfter("auth.success.basic").longValue() shouldBe basicBefore

    Get(s"/rest/ui/events?token=$token") ~> route ~> check:
      status shouldBe StatusCodes.OK
      contentType.mediaType.value shouldBe "text/event-stream"

    Post(
      "/rest/user/profile",
      HttpEntity(ContentTypes.`application/json`, """{"currentPassword":"secret12","newApiKey":true}""")
    ) ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.OK

    Get(s"/rest/ui/events?token=$token") ~> route ~> check:
      status shouldBe StatusCodes.Unauthorized
