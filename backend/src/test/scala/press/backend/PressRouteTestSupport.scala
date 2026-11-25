package press.backend

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.http.scaladsl.testkit.RouteTestTimeout
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.DurationInt

object PressRouteTestSupport:
  val defaultRouteTestTimeout: RouteTestTimeout = RouteTestTimeout(15.seconds)

  def blockingDispatcher(using sys: ActorSystem): ExecutionContext =
    sys.dispatchers.lookup("pekko.actor.press-blocking-dispatcher")
