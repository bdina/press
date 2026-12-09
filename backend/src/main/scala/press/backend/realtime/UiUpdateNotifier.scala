package press.backend.realtime

import org.apache.pekko.NotUsed
import org.apache.pekko.stream.BoundedSourceQueue
import org.apache.pekko.stream.QueueOfferResult
import org.apache.pekko.stream.scaladsl.Source
import press.backend.metrics.PressMetrics

import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import scala.concurrent.ExecutionContext
import scala.concurrent.duration.DurationInt
import scala.jdk.CollectionConverters.*

final case class UiUpdateEvent(
    treeChanged: Boolean,
    entriesChanged: Boolean,
    source: String,
    heartbeat: Boolean
)

object UiUpdateNotifier:
  private final case class TokenState(userId: UUID, expiresAtMs: Long)

  private val random = SecureRandom()
  private val tokenStore = ConcurrentHashMap[String, TokenState]()
  private val subscribers = ConcurrentHashMap[UUID, ConcurrentHashMap[Long, BoundedSourceQueue[UiUpdateEvent]]]()
  private val subscriberIds = AtomicLong(0L)

  private val eventName = "ui-update"
  private val connectedEvent = UiUpdateEvent(treeChanged = false, entriesChanged = false, source = "connected", heartbeat = false)
  private val heartbeatEvent = UiUpdateEvent(treeChanged = false, entriesChanged = false, source = "heartbeat", heartbeat = true)

  def publishTreeAndEntries(userId: UUID, source: String): Unit =
    publish(
      userId,
      UiUpdateEvent(
        treeChanged = true,
        entriesChanged = true,
        source = source,
        heartbeat = false
      )
    )

  def publishTree(userId: UUID, source: String): Unit =
    publish(
      userId,
      UiUpdateEvent(
        treeChanged = true,
        entriesChanged = false,
        source = source,
        heartbeat = false
      )
    )

  def publishEntries(userId: UUID, source: String): Unit =
    publish(
      userId,
      UiUpdateEvent(
        treeChanged = false,
        entriesChanged = true,
        source = source,
        heartbeat = false
      )
    )

  def issueToken(
      userId: UUID,
      ttlSeconds: Int = 300,
      nowMs: Long = Instant.now().toEpochMilli
  ): (String, Int) =
    cleanupExpiredTokens(nowMs)
    val b = new Array[Byte](24)
    random.nextBytes(b)
    val token = Base64.getUrlEncoder.withoutPadding().encodeToString(b)
    val expiresAtMs = nowMs + ttlSeconds.toLong * 1000L
    val _ = tokenStore.put(token, TokenState(userId = userId, expiresAtMs = expiresAtMs))
    (token, ttlSeconds)

  def validateToken(token: String, nowMs: Long = Instant.now().toEpochMilli): Option[UUID] =
    cleanupExpiredTokens(nowMs)
    Option(tokenStore.get(token)).filter(_.expiresAtMs > nowMs).map(_.userId)

  def revokeTokensForUser(userId: UUID): Unit =
    val _ = tokenStore.entrySet().removeIf(_.getValue.userId == userId)

  def subscribe(userId: UUID)(using ExecutionContext): Source[UiUpdateEvent, NotUsed] =
    val sid = subscriberIds.incrementAndGet()
    val queueSource =
      Source
        .queue[UiUpdateEvent](64)
        .mapMaterializedValue: q =>
          val byUser = subscribers.computeIfAbsent(userId, _ => ConcurrentHashMap[Long, BoundedSourceQueue[UiUpdateEvent]]())
          byUser.put(sid, q)
          val _ = q.offer(connectedEvent)
          NotUsed
    queueSource
      .keepAlive(20.seconds, () => heartbeatEvent)
      .watchTermination { (_, done) =>
        done.onComplete: _ =>
          Option(subscribers.get(userId)).foreach: byUser =>
            byUser.remove(sid)
            if byUser.isEmpty then
              val _ = subscribers.remove(userId)
              ()
        NotUsed
      }

  def toSseData(event: UiUpdateEvent): String =
    val json =
      s"""{"treeChanged":${event.treeChanged},"entriesChanged":${event.entriesChanged},"source":"${sanitize(event.source)}","heartbeat":${event.heartbeat}}"""
    s"event: $eventName\ndata: $json\n\n"

  private def sanitize(s: String): String =
    s.flatMap:
      case '"' => "\\\""
      case '\\' => "\\\\"
      case '\n' => " "
      case '\r' => " "
      case c => c.toString

  def activeSubscriberCount: Int =
    var total = 0
    val it = subscribers.values().iterator()
    while it.hasNext do total += it.next().size()
    total

  def activeTokenCount: Int = activeTokenCountAt(Instant.now().toEpochMilli)

  private[backend] def activeTokenCountAt(nowMs: Long): Int =
    cleanupExpiredTokens(nowMs)
    tokenStore.size()

  private[backend] def clearTokensForTest(): Unit =
    tokenStore.clear()

  private def publish(userId: UUID, event: UiUpdateEvent): Unit =
    Option(subscribers.get(userId)).foreach: byUser =>
      byUser.values().asScala.foreach: q =>
        val res = q.offer(event)
        PressMetrics.current.recordSseEvent(delivered = res == QueueOfferResult.Enqueued)

  private def cleanupExpiredTokens(nowMs: Long): Unit =
    val _ = tokenStore.entrySet().removeIf(_.getValue.expiresAtMs <= nowMs)
