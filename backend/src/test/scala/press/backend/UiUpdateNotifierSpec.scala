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
import press.backend.repository.jdbc.ResourceId
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.DurationInt

@RunWith(classOf[JUnitRunner])
final class UiUpdateNotifierSpec extends AnyFunSuite, Matchers:

  test("issued token validates to the same user"):
    UiUpdateNotifier.clearTokensForTest()
    val u = ResourceId.newId()
    val (token, _) = UiUpdateNotifier.issueToken(u, ttlSeconds = 30)
    UiUpdateNotifier.validateToken(token) shouldBe Some(u)

  test("activeTokenCountAt prunes expired tokens and validateToken stays reusable within TTL"):
    UiUpdateNotifier.clearTokensForTest()
    val u = ResourceId.newId()
    val t0 = 1_000_000L
    val (token, ttl) = UiUpdateNotifier.issueToken(u, ttlSeconds = 300, nowMs = t0)
    ttl shouldBe 300

    UiUpdateNotifier.activeTokenCountAt(t0) shouldBe 1
    UiUpdateNotifier.validateToken(token, nowMs = t0 + 10_000L) shouldBe Some(u)
    UiUpdateNotifier.validateToken(token, nowMs = t0 + 299_999L) shouldBe Some(u)
    UiUpdateNotifier.activeTokenCountAt(t0 + 299_999L) shouldBe 1

    UiUpdateNotifier.activeTokenCountAt(t0 + 300_000L) shouldBe 0
    UiUpdateNotifier.validateToken(token, nowMs = t0 + 300_000L) shouldBe None

  test("revokeTokensForUser removes only the target user tokens"):
    UiUpdateNotifier.clearTokensForTest()
    val userA = ResourceId.newId()
    val userB = ResourceId.newId()
    val t0 = 2_000_000L
    val (tokA1, _) = UiUpdateNotifier.issueToken(userA, ttlSeconds = 300, nowMs = t0)
    val (tokA2, _) = UiUpdateNotifier.issueToken(userA, ttlSeconds = 300, nowMs = t0)
    val (tokB, _) = UiUpdateNotifier.issueToken(userB, ttlSeconds = 300, nowMs = t0)
    UiUpdateNotifier.activeTokenCountAt(t0) shouldBe 3

    UiUpdateNotifier.revokeTokensForUser(userA)

    UiUpdateNotifier.activeTokenCountAt(t0) shouldBe 1
    UiUpdateNotifier.validateToken(tokA1, nowMs = t0) shouldBe None
    UiUpdateNotifier.validateToken(tokA2, nowMs = t0) shouldBe None
    UiUpdateNotifier.validateToken(tokB, nowMs = t0) shouldBe Some(userB)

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
    val u1 = ResourceId.newId()
    val u2 = ResourceId.newId()
    try
      val user1F = UiUpdateNotifier.subscribe(u1).take(2).runFold(List.empty[String]):
        case (acc, ev) => acc :+ UiUpdateNotifier.toSseData(ev)
      val user2F = UiUpdateNotifier.subscribe(u2).take(1).runFold(List.empty[String]):
        case (acc, ev) => acc :+ UiUpdateNotifier.toSseData(ev)
      UiUpdateNotifier.publishTreeAndEntries(u1, "test")
      val user1Events = Await.result(user1F, 5.seconds)
      val user2Events = Await.result(user2F, 5.seconds)
      user1Events.exists(_.contains("test")) shouldBe true
      user2Events.exists(_.contains("test")) shouldBe false
    finally
      val _ = Await.result(summon[ActorSystem].terminate(), 5.seconds)
