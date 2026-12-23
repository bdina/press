package press.backend

import com.typesafe.config.ConfigFactory
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.PressRoutes
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner

import scala.concurrent.Await
import scala.concurrent.duration.*

@RunWith(classOf[JUnitRunner])
final class PressUiRoutesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  private def routeWithDs(memName: String) =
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

  test("ui shell routes serve index asset and favicon"):
    val route = routeWithDs("press_ui_routes")

    Get("/") ~> route ~> check:
      status shouldBe StatusCodes.OK
      val html = responseAs[String]
      html should include("""<meta name="color-scheme" content="light dark"/>""")
      html should include("""<link rel="icon" href="/favicon.ico" sizes="any"/>""")
      html should include("""<link rel="icon" href="/assets/favicon.svg" type="image/svg+xml"/>""")
      html should include("""<script src="/assets/theme-init.js"></script>""")
      html should include("""<link rel="stylesheet" href="/assets/press.css"/>""")
      html should include("""<script type="module" src="/assets/press-frontend.js"></script>""")
      html should include(""""react": "https://esm.sh/react@19.3.1"""")
      html should include(""""react-dom/client": "https://esm.sh/react-dom@19.3.1/client"""")

    Get("/assets/favicon.svg") ~> route ~> check:
      status shouldBe StatusCodes.OK
      contentType.mediaType.value shouldBe "image/svg+xml"
      val svg = responseAs[String]
      svg should include("<svg")
      svg should include("""viewBox="0 0 32 32"""")
      svg.toLowerCase should not include "<script"
      """(?i)\son[a-z]+\s*=""".r.findFirstIn(svg) shouldBe None

    Get("/assets/press.css") ~> route ~> check:
      status shouldBe StatusCodes.OK
      val css = responseAs[String]
      css should include("@media (prefers-color-scheme: dark)")
      css should include("""[data-theme="dark"]""")
      css should include("--nnw-accent")

    Get("/assets/theme-init.js") ~> route ~> check:
      status shouldBe StatusCodes.OK
      val initJs = responseAs[String]
      initJs should include("press.theme.mode")
      initJs should include("prefers-color-scheme: dark")

    Get("/assets/press-frontend.js") ~> route ~> check:
      status shouldBe StatusCodes.OK
      val js = responseAs[String]
      js.trim should not be empty
      js should include("""from "react"""")
      js should include("""from "react-dom/client"""")

    Get("/favicon.ico") ~> route ~> check:
      status shouldBe StatusCodes.OK
      val bytes = Await.result(responseEntity.toStrict(3.seconds), 5.seconds).data.toArray
      bytes.length should be > 38
      bytes.take(6) shouldBe Array[Byte](0, 0, 1, 0, 2, 0)
      bytes(6) shouldBe 16.toByte
      bytes(7) shouldBe 16.toByte
      bytes(12) shouldBe 32.toByte
      bytes(22) shouldBe 32.toByte
      bytes(23) shouldBe 32.toByte
      bytes(28) shouldBe 32.toByte
      bytes.drop(38 + 40).take(16 * 16 * 4).grouped(4).map(_.toSeq).toSet.size should be > 2
