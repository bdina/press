package press.backend.api

import com.scalarometer.statistics.StopWatch
import org.apache.pekko.http.scaladsl.model.HttpMethods
import org.apache.pekko.http.scaladsl.model.HttpRequest
import org.apache.pekko.http.scaladsl.server.AuthenticationFailedRejection
import org.apache.pekko.http.scaladsl.server.Directive
import org.apache.pekko.http.scaladsl.server.Directive0
import org.apache.pekko.http.scaladsl.server.Directives.pass
import org.apache.pekko.http.scaladsl.server.Rejection
import org.apache.pekko.http.scaladsl.server.RouteResult
import org.slf4j.LoggerFactory
import org.slf4j.MDC
import press.backend.config.AppConfig
import press.backend.metrics.PressMetrics

import java.util.UUID
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success

object RequestLoggingDirectives:
  private val log = LoggerFactory.getLogger("press.backend.request")
  private val requestIdKey = "requestId"

  private val MaxRequestIdLength = 64

  private def isSafeRequestId(v: String): Boolean =
    v.nonEmpty && v.length <= MaxRequestIdLength && v.forall: c =>
      (c >= 'A' && c <= 'Z') ||
      (c >= 'a' && c <= 'z') ||
      (c >= '0' && c <= '9') ||
      c == '.' || c == '_' || c == '-'

  private[api] def requestIdFor(req: HttpRequest): String =
    req.headers.find(_.is("x-request-id")) match
      case Some(h) =>
        val v = h.value.trim
        if isSafeRequestId(v) then v else UUID.randomUUID().toString
      case None =>
        UUID.randomUUID().toString

  private[api] def accessLogLevel(
    status: Int,
    logClientErrors: Boolean,
    isHealthcheck: Boolean = false
  ): String =
    if status >= 500 then "ERROR"
    else if status >= 400 then if logClientErrors then "INFO" else "DEBUG"
    else if isHealthcheck then "DEBUG"
    else "INFO"

  private def routeStatus(rejections: List[Rejection]): Int =
    if rejections.exists(_.isInstanceOf[AuthenticationFailedRejection]) then 401
    else if rejections.nonEmpty then 404
    else 404

  private def statusFromRouteResult(rr: RouteResult): Int =
    rr match
      case RouteResult.Complete(resp) => resp.status.intValue
      case RouteResult.Rejected(rj) => routeStatus(rj.toList)

  def withRequestMdcAndAccessLog(cfg: AppConfig): Directive0 =
    withRequestMdcAndAccessLog(cfg, PressMetrics.current)

  def withRequestMdcAndAccessLog(cfg: AppConfig, metrics: PressMetrics): Directive0 =
    if !cfg.loggingRequestEnabled && !metrics.config.enabled then pass
    else
      Directive { inner => ctx =>
        given ExecutionContext = ctx.executionContext
        val req = ctx.request
        val path = req.uri.path.toString
        val isHealthcheck = req.method == HttpMethods.GET && path == "/rest/server/get"
        val isGreader = path.startsWith("/api/greader.php")
        val isSse = path == "/rest/ui/events"
        val rid = if cfg.loggingRequestEnabled then requestIdFor(req) else ""
        val started = StopWatch.Marker.now
        metrics.recordHttpRequestStart()
        def clearMdc(): Unit =
          if cfg.loggingRequestEnabled then MDC.remove(requestIdKey)
        def recordCompletion(rr: RouteResult): Unit =
          val status = statusFromRouteResult(rr)
          val durationMs = started.elapsed
          metrics.recordHttpRequestComplete(status, durationMs, isGreader, isHealthcheck, isSse)
          if cfg.loggingRequestEnabled then
            val method = req.method.value
            val msg =
              s"access method=$method path=$path status=$status durationMs=$durationMs requestId=$rid"
            accessLogLevel(status, cfg.loggingRequestLogClientErrors, isHealthcheck) match
              case "ERROR" => log.error(msg)
              case "DEBUG" => log.debug(msg)
              case _ => log.info(msg)
        val innerFuture =
          if cfg.loggingRequestEnabled then
            MDC.put(requestIdKey, rid)
            try inner(())(ctx)
            finally clearMdc()
          else inner(())(ctx)
        innerFuture.transformWith:
          case Success(rr) =>
            if cfg.loggingRequestEnabled then MDC.put(requestIdKey, rid)
            try recordCompletion(rr)
            finally clearMdc()
            Future.successful(rr)
          case Failure(e) =>
            val durationMs = started.elapsed
            metrics.recordHttpRequestFailure(durationMs, isGreader, isHealthcheck)
            if cfg.loggingRequestEnabled then
              MDC.put(requestIdKey, rid)
              try
                log.error(
                  s"access failure method=${req.method.value} path=$path durationMs=$durationMs requestId=$rid",
                  e
                )
              finally clearMdc()
            Future.failed(e)
      }
