package press.backend

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.stream.Materializer
import org.apache.pekko.stream.SystemMaterializer
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.realtime.UiUpdateEvent
import press.backend.realtime.UiUpdateNotifier
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.DurationInt

@RunWith(classOf[JUnitRunner])
final class UiUpdateNotifierSpec extends AnyFunSuite, Matchers:

  test("issued token validates to the same user"):
    val (token, _) = UiUpdateNotifier.issueToken(77L, ttlSeconds = 30)
    UiUpdateNotifier.validateToken(token) shouldBe Some(77L)

  test("sse frames use event ui-update and a single data json line"):
    val sse =
      UiUpdateNotifier.toSseData(
        UiUpdateEvent(
          treeChanged = true,
          entriesChanged = true,
          source = "entry.mark",
          heartbeat = false
        )
      )
    sse should startWith("event: ui-update\ndata:")
    sse should include(""""source":"entry.mark"""")

  test("events are scoped to the user"):
    given ActorSystem = ActorSystem("ui-update-notifier-spec")
    given Materializer = SystemMaterializer(summon[ActorSystem]).materializer
    given ExecutionContext = summon[ActorSystem].dispatcher
    try
      val user1F = UiUpdateNotifier.subscribe(1L).take(2).runFold(List.empty[String]):
        case (acc, ev) => acc :+ UiUpdateNotifier.toSseData(ev)
      val user2F = UiUpdateNotifier.subscribe(2L).take(1).runFold(List.empty[String]):
        case (acc, ev) => acc :+ UiUpdateNotifier.toSseData(ev)
      UiUpdateNotifier.publishTreeAndEntries(1L, "test")
      val user1Events = Await.result(user1F, 5.seconds)
      val user2Events = Await.result(user2F, 5.seconds)
      user1Events.exists(_.contains("test")) shouldBe true
      user2Events.exists(_.contains("test")) shouldBe false
    finally
      val _ = Await.result(summon[ActorSystem].terminate(), 5.seconds)

