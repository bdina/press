package press.backend.api

import com.typesafe.config.ConfigFactory
import org.apache.pekko.http.scaladsl.model.HttpRequest
import org.apache.pekko.http.scaladsl.model.StatusCodes
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.apache.pekko.http.scaladsl.server.Directives.*
import org.apache.pekko.http.scaladsl.testkit.ScalatestRouteTest
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import org.slf4j.MDC
import press.backend.PressRouteTestSupport
import press.backend.config.AppConfig
import press.backend.config.MetricsConfig
import press.backend.metrics.PressMetrics

import java.util.concurrent.atomic.AtomicReference

@RunWith(classOf[JUnitRunner])
class RequestLoggingDirectivesSpec extends AnyFunSuite, Matchers, ScalatestRouteTest:
  given org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout = PressRouteTestSupport.defaultRouteTestTimeout

  test("requestIdFor uses safe header when present") {
    val req = HttpRequest().addHeader(RawHeader("X-Request-ID", "abc-123_4.5"))
    assert(RequestLoggingDirectives.requestIdFor(req) == "abc-123_4.5")
  }

  test("requestIdFor rejects unsafe or overly long header values to prevent log injection") {
    val injected = HttpRequest().addHeader(RawHeader("X-Request-ID", "bad id status=200"))
    val id1 = RequestLoggingDirectives.requestIdFor(injected)
    assert(id1 != "bad id status=200" && id1.matches("[0-9a-f-]+"))

    val longVal = "a".repeat(65)
    val tooLong = HttpRequest().addHeader(RawHeader("X-Request-ID", longVal))
    val id2 = RequestLoggingDirectives.requestIdFor(tooLong)
    assert(id2.length == 36 && id2 != longVal)
  }

  test("requestIdFor generates uuid when header absent") {
    val req = HttpRequest()
    val id = RequestLoggingDirectives.requestIdFor(req)
    assert(id.nonEmpty && id != "abc-123")
  }

  test("accessLogLevel 5xx is ERROR even for healthcheck") {
    assert(RequestLoggingDirectives.accessLogLevel(500, logClientErrors = true) == "ERROR")
    assert(RequestLoggingDirectives.accessLogLevel(500, logClientErrors = false, isHealthcheck = true) == "ERROR")
  }

  test("accessLogLevel 4xx respects logClientErrors") {
    assert(RequestLoggingDirectives.accessLogLevel(404, logClientErrors = false) == "DEBUG")
    assert(RequestLoggingDirectives.accessLogLevel(404, logClientErrors = true) == "INFO")
  }

  test("accessLogLevel 2xx is INFO for normal requests and DEBUG for healthchecks") {
    assert(RequestLoggingDirectives.accessLogLevel(200, logClientErrors = false) == "INFO")
    assert(RequestLoggingDirectives.accessLogLevel(200, logClientErrors = false, isHealthcheck = true) == "DEBUG")
  }

  test("withRequestMdcAndAccessLog propagates requestId into RouteBlocking and leaves no stale MDC") {
    val cfg = AppConfig(
      ConfigFactory
        .parseString("""press {
          http.host = "127.0.0.1"
          http.port = 0
          jdbc.url = "jdbc:h2:mem:press_mdc_test;DB_CLOSE_DELAY=-1"
          jdbc.user = sa
          jdbc.password = ""
          allow-registrations = false
          image-proxy-enabled = false
          demo-account-enabled = false
          app-version = "test"
          logging.request.enabled = true
          logging.request.log-client-errors = false
        }""")
        .resolve()
    )
    val metrics = new PressMetrics(MetricsConfig.disabled)
    val blockingEc = PressRouteTestSupport.blockingDispatcher(using system)
    val observedInBlocking = new AtomicReference[String]("")

    val route = RequestLoggingDirectives.withRequestMdcAndAccessLog(cfg, metrics):
      path("ping"):
        get:
          onSuccess(
            RouteBlocking.run {
              observedInBlocking.set(Option(MDC.get("requestId")).getOrElse(""))
              "ok"
            }(using blockingEc)
          ): body =>
            complete(StatusCodes.OK, body)

    MDC.clear()
    Get("/ping").addHeader(RawHeader("X-Request-ID", "req-first-1")) ~> route ~> check:
      status shouldBe StatusCodes.OK
      observedInBlocking.get() shouldBe "req-first-1"
    Option(MDC.get("requestId")) shouldBe None

    Get("/ping").addHeader(RawHeader("X-Request-ID", "req-second-2")) ~> route ~> check:
      status shouldBe StatusCodes.OK
      observedInBlocking.get() shouldBe "req-second-2"
    Option(MDC.get("requestId")) shouldBe None
  }
