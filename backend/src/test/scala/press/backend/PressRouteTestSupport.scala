package press.backend

import org.apache.pekko.actor.ActorSystem
import scala.concurrent.ExecutionContext

object PressRouteTestSupport:
  def blockingDispatcher(using sys: ActorSystem): ExecutionContext =
    sys.dispatchers.lookup("pekko.actor.press-blocking-dispatcher")
