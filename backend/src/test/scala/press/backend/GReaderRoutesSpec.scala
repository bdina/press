package press.backend

import com.typesafe.config.ConfigFactory
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.HttpHeader
import org.apache.pekko.http.scaladsl.model.headers.Authorization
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
import spray.json.*

import scala.concurrent.duration.*

@RunWith(classOf[JUnitRunner])
final class GReaderRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:

  implicit val routeTestTimeout: RouteTestTimeout = RouteTestTimeout(15.seconds)

  private def routeWithDs(memName: String): Route =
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
    PressRoutes.build(ds, cfg)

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
        val authLine = txt.linesIterator.find(_.startsWith("Auth=")).getOrElse(fail("no Auth"))
        val authVal = authLine.stripPrefix("Auth=").trim
        HttpHeader.parse("authorization", s"GoogleLogin auth=$authVal") match
          case HttpHeader.ParsingResult.Error(e) =>
            fail(s"Authorization should parse strictly: ${e.summary}")
          case HttpHeader.ParsingResult.Ok(h, errs) =>
            errs shouldBe Nil
            h shouldBe a[Authorization]
        Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
          addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          responseAs[String] should include("subscriptions")
        val authNetNewsWireStyle = authVal.replace('|', '/')
        Get("/api/greader.php/reader/api/0/subscription/list?output=json") ~>
          addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authNetNewsWireStyle")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          responseAs[String] should include("subscriptions")
        Get(
          "/api/greader.php/reader/api/0/stream/items/ids?output=json&n=10&s=user/-/state/com.google/reading-list"
        ) ~> addHeader(RawHeader("Authorization", s"GoogleLogin auth=$authVal")) ~> route ~> check:
          status shouldBe StatusCodes.OK
          val body = responseAs[String].parseJson.asJsObject
          body.fields should contain key "itemRefs"

  test("GoogleLogin auth value with slash is rejected by strict HTTP Authorization parse"):
    HttpHeader.parse("authorization", "GoogleLogin auth=testuser/notokenchars") match
      case HttpHeader.ParsingResult.Error(_) =>
      case HttpHeader.ParsingResult.Ok(_, err :: _) if err.summary.contains("Invalid input '/'") =>
      case ok =>
        fail(s"expected fatal or non-fatal parse failure for '/' in token, got $ok")
