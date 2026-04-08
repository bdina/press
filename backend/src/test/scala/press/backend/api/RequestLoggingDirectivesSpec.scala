package press.backend.api

import org.apache.pekko.http.scaladsl.model.HttpRequest
import org.apache.pekko.http.scaladsl.model.headers.RawHeader
import org.scalatest.funsuite.AnyFunSuite

class RequestLoggingDirectivesSpec extends AnyFunSuite:
  test("requestIdFor uses header when present") {
    val req = HttpRequest().addHeader(RawHeader("X-Request-ID", "abc-123"))
    assert(RequestLoggingDirectives.requestIdFor(req) == "abc-123")
  }

  test("requestIdFor generates uuid when header absent") {
    val req = HttpRequest()
    val id = RequestLoggingDirectives.requestIdFor(req)
    assert(id.nonEmpty && id != "abc-123")
  }

  test("accessLogLevel 5xx is ERROR") {
    assert(RequestLoggingDirectives.accessLogLevel(500, logClientErrors = true) == "ERROR")
  }

  test("accessLogLevel 4xx respects logClientErrors") {
    assert(RequestLoggingDirectives.accessLogLevel(404, logClientErrors = false) == "DEBUG")
    assert(RequestLoggingDirectives.accessLogLevel(404, logClientErrors = true) == "INFO")
  }

  test("accessLogLevel 2xx is INFO") {
    assert(RequestLoggingDirectives.accessLogLevel(200, logClientErrors = false) == "INFO")
  }
