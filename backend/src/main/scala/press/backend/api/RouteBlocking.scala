package press.backend.api

import org.slf4j.MDC
import scala.concurrent.ExecutionContext
import scala.concurrent.Future

object RouteBlocking:
  private val RequestIdKey = "requestId"

  def run[A](body: => A)(using ec: ExecutionContext): Future[A] =
    val reqId = Option(MDC.get(RequestIdKey))
    Future:
      reqId.foreach(MDC.put(RequestIdKey, _))
      try body
      finally if reqId.isDefined then MDC.remove(RequestIdKey)
