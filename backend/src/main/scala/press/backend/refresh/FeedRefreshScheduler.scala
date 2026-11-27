package press.backend.refresh

import com.scalarometer.statistics.StopWatch
import org.apache.pekko.actor.ActorSystem
import org.apache.pekko.actor.Cancellable
import org.apache.pekko.stream.Materializer
import org.apache.pekko.stream.ThrottleMode
import org.apache.pekko.stream.scaladsl.Sink
import org.apache.pekko.stream.scaladsl.Source
import org.slf4j.LoggerFactory
import press.backend.config.AppConfig
import press.backend.metrics.PressMetrics
import press.backend.repository.jdbc.JdbcFeedRepository
import press.backend.repository.jdbc.SubscribedFeedRow
import press.backend.service.FeedService
import javax.sql.DataSource
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.util.Failure
import scala.util.Success
import scala.util.Using

import java.net.URI
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

object FeedRefreshScheduler:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  private val tickRunning = AtomicBoolean(false)
  private[press] val overlapSkipCount = AtomicInteger(0)

  def start(ds: DataSource, cfg: AppConfig, blockingEc: ExecutionContext)(using
      system: ActorSystem
  ): Option[Cancellable] =
    if !cfg.refresh.enabled then None
    else
      given ExecutionContext = system.dispatcher
      given Materializer = Materializer(system)
      val r = cfg.refresh
      val job =
        system.scheduler.scheduleWithFixedDelay(r.tickInterval, r.tickInterval): () =>
          runTick(ds, cfg, blockingEc)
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
    val effectiveLr = press.backend.cache.PressCache.current.effectiveLastRefresh(row.id, row.lastRefresh)
    effectiveLr match
      case None => true
      case Some(t) =>
        val dueAt = t.plusMillis(gapMs)
        !dueAt.isAfter(now)

  private def urlForLog(url: String): String =
    val t = url.trim
    if t.length <= 96 then t
    else t.take(93) + "..."

  private def runTick(ds: DataSource, cfg: AppConfig, refreshEc: ExecutionContext)(using
      system: ActorSystem,
      mat: Materializer
  ): Unit =
    if !tickRunning.compareAndSet(false, true) then
      overlapSkipCount.incrementAndGet()
      PressMetrics.current.recordRefreshTickOverlapSkipped()
      log.debug("feedRefreshTick skipped overlapping tick")
      return
    given ExecutionContext = system.dispatcher
    val tickStarted = StopWatch.Marker.now
    val now = Instant.now()
    val dueFut: Future[List[SubscribedFeedRow]] = Future {
      Using.resource(ds.getConnection): c =>
        JdbcFeedRepository
          .listSubscribedFeeds(c)
          .filter(row => feedIsDue(row, now, cfg))
          .toList
    }(using refreshEc)

    val tickDone: Future[Unit] = dueFut.flatMap: due =>
      if due.isEmpty then
        log.debug("feedRefreshTick dueCount=0")
        Future.successful(())
      else
        val r = cfg.refresh
        val okCount = AtomicInteger(0)
        val changedCount = AtomicInteger(0)
        val failedCount = AtomicInteger(0)
        Source(due)
          .groupBy(maxSubstreams = 256, row => hostKey(row.rssUrl))
          .throttle(1, r.perHostMinInterval, 1, ThrottleMode.shaping)
          .mapAsyncUnordered(r.parallelism): row =>
            (Future:
              val res = FeedService.refreshSingleFeedDetailed(
                ds,
                row.id,
                row.rssUrl,
                cfg.maxFeedFetchBytes,
                priorErrorCount = row.errorCount,
                dbLastRefresh = row.lastRefresh,
                timestampPersistInterval = r.timestampPersistInterval
              )
              if res.ok then
                val _ = okCount.incrementAndGet()
                if res.entriesChanged > 0 then
                  val _ = changedCount.addAndGet(res.entriesChanged)
              else
                val _ = failedCount.incrementAndGet()
                log.warn(
                  "scheduledFeedRefresh failed feedId={} hostKey={} rssUrl={}",
                  java.lang.Long.valueOf(row.id),
                  hostKey(row.rssUrl),
                  urlForLog(row.rssUrl)
                )
              ()
            )(using refreshEc)
          .mergeSubstreams
          .runWith(Sink.ignore)
          .map: _ =>
            val durationMs = tickStarted.elapsed
            val ok = okCount.get()
            val changed = changedCount.get()
            val failed = failedCount.get()
            val hadActivity = changed > 0 || failed > 0
            PressMetrics.current.recordRefreshTickCompleted(due.size, durationMs, hadActivity = hadActivity)
            if hadActivity then
              log.info(
                "feedRefreshTick dueCount={} ok={} changed={} failed={} durationMs={}",
                java.lang.Integer.valueOf(due.size),
                java.lang.Integer.valueOf(ok),
                java.lang.Integer.valueOf(changed),
                java.lang.Integer.valueOf(failed),
                java.lang.Long.valueOf(durationMs)
              )
            else
              log.debug(
                "feedRefreshTick dueCount={} ok={} changed=0 failed=0 durationMs={}",
                java.lang.Integer.valueOf(due.size),
                java.lang.Integer.valueOf(ok),
                java.lang.Long.valueOf(durationMs)
              )

    tickDone.onComplete:
      case Success(_) =>
        tickRunning.set(false)
      case Failure(e) =>
        tickRunning.set(false)
        log.error("feedRefreshTick failed unexpectedly", e)
