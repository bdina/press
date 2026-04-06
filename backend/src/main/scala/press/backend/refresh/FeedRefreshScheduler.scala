package press.backend.refresh

import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.stream.Materializer
import org.apache.pekko.stream.ThrottleMode
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import press.backend.config.AppConfig
import press.backend.repository.jdbc.JdbcFeedRepository
import press.backend.repository.jdbc.SubscribedFeedRow
import press.backend.service.FeedService
import javax.sql.DataSource
import scala.concurrent.Await
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.concurrent.blocking
import scala.concurrent.duration.Duration
import scala.util.Using
import java.net.URI
import java.time.Instant

object FeedRefreshScheduler:
  def start(ds: DataSource, cfg: AppConfig)(using system: ActorSystem): Option[Cancellable] =
    if !cfg.refresh.enabled then None
    else
      given ExecutionContext = system.dispatcher
      given Materializer = Materializer(system)
      val r = cfg.refresh
      val job =
        system.scheduler.scheduleWithFixedDelay(r.tickInterval, r.tickInterval): () =>
          runTick(ds, cfg)
      Some(job)

  private def hostKey(rssUrl: String): String =
    val t = rssUrl.trim
    if t.isEmpty then "_empty"
    else
      try
        val h = URI.create(t).getHost
        if h != null && h.nonEmpty then h
        else "_nohost"
      catch case _: Exception =>
        "h" + Integer.toUnsignedString(rssUrl.hashCode)

  private def feedIsDue(row: SubscribedFeedRow, now: Instant, cfg: AppConfig): Boolean =
    val base = cfg.refresh.minIntervalPerFeed
    val mult =
      if row.errorCount <= 0 then 1
      else
        val p = math.min(row.errorCount, cfg.refresh.maxBackoffExponent)
        1 << p
    val gapMs = base.toMillis * mult.toLong
    row.lastRefresh match
      case None => true
      case Some(t) =>
        val dueAt = t.plusMillis(gapMs)
        !dueAt.isAfter(now)

  private def runTick(ds: DataSource, cfg: AppConfig)(using ExecutionContext, Materializer): Unit =
    val now = Instant.now()
    val due =
      Using.resource(ds.getConnection): c =>
        JdbcFeedRepository
          .listSubscribedFeeds(c)
          .filter(row => feedIsDue(row, now, cfg))
          .toList
    if due.isEmpty then ()
    else
      val r = cfg.refresh
      val done =
        Source(due)
          .groupBy(maxSubstreams = 256, row => hostKey(row.rssUrl))
          .throttle(1, r.perHostMinInterval, 1, ThrottleMode.shaping)
          .mapAsyncUnordered(r.parallelism): row =>
            Future(blocking(FeedService.refreshSingleFeed(ds, row.id, row.rssUrl)))
          .mergeSubstreams
          .runWith(Sink.ignore)
      (Await.result(done, Duration.Inf): Unit)
