package press.backend.api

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

import java.util.UUID
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success

object RequestLoggingDirectives:
  private val log = LoggerFactory.getLogger("press.backend.request")
  private val requestIdKey = "requestId"

  private[api] def requestIdFor(req: HttpRequest): String =
    req.headers.find(_.is("x-request-id")) match
      case Some(h) =>
        val v = h.value.trim
        if v.isEmpty then UUID.randomUUID().toString else v
      case None =>
        UUID.randomUUID().toString

  private[api] def accessLogLevel(status: Int, logClientErrors: Boolean): String =
    if status >= 500 then "ERROR"
    else if status >= 400 then if logClientErrors then "INFO" else "DEBUG"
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
    if !cfg.loggingRequestEnabled then pass
    else
      Directive { inner => ctx =>
        given ExecutionContext = ctx.executionContext
        val req = ctx.request
        val rid = requestIdFor(req)
        MDC.put(requestIdKey, rid)
        val startNs = System.nanoTime()
        def clearMdc(): Unit =
          MDC.remove(requestIdKey)
        def emitAccessLine(rr: RouteResult): Unit =
          val status = statusFromRouteResult(rr)
          val durationMs = (System.nanoTime() - startNs) / 1_000_000L
          val method = req.method.value
          val path = req.uri.path.toString
          val msg =
            s"access method=$method path=$path status=$status durationMs=$durationMs requestId=$rid"
          accessLogLevel(status, cfg.loggingRequestLogClientErrors) match
            case "ERROR" => log.error(msg)
            case "DEBUG" => log.debug(msg)
            case _ => log.info(msg)
        inner(())(ctx).transformWith:
          case Success(rr) =>
            try emitAccessLine(rr)
            finally clearMdc()
            Future.successful(rr)
          case Failure(e) =>
            val durationMs = (System.nanoTime() - startNs) / 1_000_000L
            log.error(
              s"access failure method=${req.method.value} path=${req.uri.path} durationMs=$durationMs requestId=$rid",
              e
            )
            clearMdc()
            Future.failed(e)
      }

