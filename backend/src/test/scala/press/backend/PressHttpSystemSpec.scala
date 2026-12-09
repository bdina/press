package press.backend

import com.typesafe.config.ConfigFactory
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.apache.pekko.http.scaladsl.Http
import org.apache.pekko.http.scaladsl.model.ContentTypes
import org.apache.pekko.http.scaladsl.model.HttpEntity
import org.apache.pekko.http.scaladsl.model.HttpMethods
import org.apache.pekko.http.scaladsl.model.HttpRequest
import org.apache.pekko.http.scaladsl.model.HttpResponse
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.Authorization
import org.apache.pekko.http.scaladsl.model.headers.BasicHttpCredentials
import org.apache.pekko.http.scaladsl.server.Route
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.JsonFormats.given
import press.backend.api.PressRoutes
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import spray.json.JsBoolean
import spray.json.JsObject
import spray.json.JsString
import spray.json.enrichString

import java.util.UUID

import scala.concurrent.Await
import scala.concurrent.duration.*
import scala.io.Source

@RunWith(classOf[JUnitRunner])
final class PressHttpSystemSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  override def testConfig =
    ConfigFactory.parseString("pekko.loglevel = WARNING").withFallback(ConfigFactory.load())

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
    PressRoutes.build(ds, cfg, PressRouteTestSupport.blockingDispatcher(using system))

  private def rssFixture: String =
    val stream = getClass.getResourceAsStream("/feed/rss.xml")
    try Source.fromInputStream(stream, "UTF-8").mkString
    finally stream.close()

  private def strictBody(resp: HttpResponse): String =
    Await.result(resp.entity.toStrict(5.seconds), 10.seconds).data.utf8String

  private def initialSetupRequired(json: String): Boolean =
    json.parseJson.asJsObject.fields("initialSetupRequired") match
      case JsBoolean(b) => b
      case _ => fail("initialSetupRequired not a boolean")

  private def getJson(uri: String): String =
    val resp = Await.result(Http().singleRequest(HttpRequest(uri = uri)), 30.seconds)
    resp.status shouldBe StatusCodes.OK
    strictBody(resp)

  private def postJson(uri: String, body: String): HttpResponse =
    val req = HttpRequest(
      method = HttpMethods.POST,
      uri = uri,
      entity = HttpEntity(ContentTypes.`application/json`, body)
    )
    Await.result(Http().singleRequest(req), 30.seconds)

  private def postJsonAuth(uri: String, body: String, creds: BasicHttpCredentials): HttpResponse =
    val req = HttpRequest(
      method = HttpMethods.POST,
      uri = uri,
      headers = List(Authorization(creds)),
      entity = HttpEntity(ContentTypes.`application/json`, body)
    )
    Await.result(Http().singleRequest(req), 60.seconds)

  private def getAuth(uri: String, creds: BasicHttpCredentials): HttpResponse =
    val req = HttpRequest(uri = uri, headers = List(Authorization(creds)))
    Await.result(Http().singleRequest(req), 30.seconds)

  test("bound HTTP server: server info, initial setup, basic auth, subscribe"):
    val mockFeed = MockWebServer()
    mockFeed.enqueue(
      MockResponse()
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    mockFeed.start()
    try
      val feedUrl = mockFeed.url("/feed.xml").toString
      val route = routeWithDs("press_http_system_1")
      val binding = Await.result(Http().newServerAt("127.0.0.1", 0).bind(route), 30.seconds)
      val port = binding.localAddress.getPort
      val base = s"http://127.0.0.1:$port"
      try
        initialSetupRequired(getJson(s"$base/rest/server/get")) shouldBe true
        postJson(s"$base/rest/user/initialSetup", """{"name":"admin","password":"secret12","email":"a@b.c"}""")
          .status shouldBe StatusCodes.OK
        initialSetupRequired(getJson(s"$base/rest/server/get")) shouldBe false
        val creds = BasicHttpCredentials("admin", "secret12")
        val subscribeJson =
          JsObject("title" -> JsString("Bogus"), "url" -> JsString(feedUrl)).compactPrint
        val subResp =
          postJsonAuth(s"$base/rest/feed/subscribe", subscribeJson, creds)
        subResp.status shouldBe StatusCodes.OK
        val subId = strictBody(subResp).parseJson.convertTo[UUID]
        subId.version() shouldBe 7
        getAuth(s"$base/rest/feed/get/$subId", creds).status shouldBe StatusCodes.OK
      finally (Await.result(binding.unbind(), 10.seconds): Unit)
    finally mockFeed.shutdown()
