package press.backend

import com.typesafe.config.ConfigFactory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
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
import press.backend.api.PressRoutes
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner

@RunWith(classOf[JUnitRunner])
final class ImageProxyRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  private def routeProxyEnabled(memName: String): Route =
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:${memName};DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = false
        image-proxy-enabled = true
        demo-account-enabled = false
        app-version = "test"
        }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    given org.apache.pekko.actor.ActorSystem = system
    given scala.concurrent.ExecutionContext = system.dispatcher
    PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))

  test("proxy returns 403 when disabled"):
    val cfg = AppConfig(
      ConfigFactory
        .parseString("""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:press_proxy_off;DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = false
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
    val route = PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))
    Post(
      "/rest/user/initialSetup",
      HttpEntity(ContentTypes.`application/json`, """{"name":"a","password":"secret12","email":"a@b.c"}""")
    ) ~> route ~> check:
      status shouldBe StatusCodes.OK
    val creds = BasicHttpCredentials("a", "secret12")
    Get("/rest/server/proxy?u=https://example.com/x.png") ~> addCredentials(creds) ~> route ~> check:
      status shouldBe StatusCodes.Forbidden

  test("proxy fetches image bytes when enabled"):
    val server = MockWebServer()
    val buf = Buffer()
    buf.writeByte(0xff.toByte)
    buf.writeByte(0xd8.toByte)
    server.enqueue(
      MockResponse()
        .setBody(buf)
        .addHeader("Content-Type", "image/jpeg")
    )
    server.start()
    try
      val route = routeProxyEnabled("press_proxy_on")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"a","password":"secret12","email":"a@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("a", "secret12")
      val u = server.url("/i.png").toString
      Get(s"/rest/server/proxy?u=$u") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.OK
        response.entity.isKnownEmpty shouldBe false
    finally server.shutdown()

  test("proxy rejects upstream image larger than max body"):
    val server = MockWebServer()
    val oversized = Array.fill[Byte](2_000_001)(0x2a)
    val buf = Buffer()
    buf.write(oversized)
    server.enqueue(
      MockResponse()
        .setBody(buf)
        .addHeader("Content-Type", "image/jpeg")
    )
    server.start()
    try
      val route = routeProxyEnabled("press_proxy_big")
      Post(
        "/rest/user/initialSetup",
        HttpEntity(ContentTypes.`application/json`, """{"name":"b","password":"secret12","email":"b@b.c"}""")
      ) ~> route ~> check:
        status shouldBe StatusCodes.OK
      val creds = BasicHttpCredentials("b", "secret12")
      val u = server.url("/huge.jpg").toString
      Get(s"/rest/server/proxy?u=$u") ~> addCredentials(creds) ~> route ~> check:
        status shouldBe StatusCodes.ServiceUnavailable
    finally server.shutdown()
