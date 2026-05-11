package press.backend.api

import scala.concurrent.ExecutionContext
import scala.concurrent.Future

object RouteBlocking:
  def run[A](body: => A)(using ec: ExecutionContext): Future[A] = Future(body)
