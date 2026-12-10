package press.backend.service

import com.scalarometer.statistics.StopWatch
import press.backend.api.AuthUser
import press.backend.api.dto.*
import press.backend.feed.ImageHttpFetch
import press.backend.feed.RssHttpFetch
import press.backend.feed.RssParser
import press.backend.feed.RssXmlBuilder
import press.backend.metrics.FeedRefreshOutcome
import press.backend.metrics.PressMetrics
import press.backend.repository.jdbc.JdbcFeedCategoryRepository
import press.backend.repository.jdbc.JdbcFeedEntryRepository
import press.backend.repository.jdbc.JdbcFeedEntryRepository.EntryScope
import press.backend.repository.jdbc.JdbcFeedRepository
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository.SubscriptionRow
import press.backend.repository.jdbc.ResourceId
import press.backend.realtime.UiUpdateNotifier
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.concurrent.duration.Duration
import scala.concurrent.duration.FiniteDuration
import scala.util.Using

object FeedService:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  private val MaxLimit = 1000
  private val DefaultMaxFeedBytes = 5_242_880

  private def sha256Hex(bytes: Array[Byte]): String =
    val md = java.security.MessageDigest.getInstance("SHA-256")
    val digest = md.digest(bytes)
    val sb = new java.lang.StringBuilder(digest.length * 2)
    var i = 0
    while i < digest.length do
      val b = digest(i).toInt & 0xff
      if b < 16 then
        val _ = sb.append('0')
      val _ = sb.append(Integer.toHexString(b))
      i += 1
    sb.toString

  private final case class ParsedFeedFetch(
      resolvedUrl: String,
      title: Option[String],
      titleHint: Option[String],
      link: Option[String],
      items: List[JdbcFeedEntryRepository.FeedItemUpsert],
      fetchedAt: Instant,
      etag: Option[String],
      lastModified: Option[String],
      bodyHash: String
  )

  private[backend] def sanitizeForLog(raw: String, maxLen: Int = 200): String =
    val cleaned = raw.map(ch => if ch < ' ' || ch == 127 then ' ' else ch).trim
    if cleaned.length <= maxLen then cleaned
    else cleaned.take(maxLen - 3) + "..."

  private[backend] def urlForLog(rawUrl: String): String =
    val trimmed = rawUrl.trim
    val withoutUserInfo =
      try
        val uri = java.net.URI.create(trimmed)
        if uri.getRawUserInfo != null then
          val portPart = if uri.getPort >= 0 then s":${uri.getPort}" else ""
          val pathPart = Option(uri.getRawPath).getOrElse("")
          val queryPart = Option(uri.getRawQuery).map("?" + _).getOrElse("")
          s"${Option(uri.getScheme).getOrElse("")}://${Option(uri.getHost).getOrElse("")}$portPart$pathPart$queryPart"
        else trimmed
      catch case _: Exception => trimmed
    sanitizeForLog(withoutUserInfo, maxLen = 160)

  private def fetchAndParseFeed(url: String, maxFeedBytes: Int): Either[ApiError, ParsedFeedFetch] =
    RssHttpFetch.fetchOrDiscover(url, maxFeedBytes, validateFeed = bytes => RssParser.parse(bytes).isRight) match
      case Left(msg) =>
        log.warn("feedFetch failed url={} code={} reason={}", urlForLog(url), "FETCH_FAILED", sanitizeForLog(msg))
        Left(ApiError(msg, Some("FETCH_FAILED")))
      case Right(RssHttpFetch.FetchResult.NotModified) =>
        log.warn("feedFetch failed url={} code={} reason={}", urlForLog(url), "FETCH_FAILED", "unexpected 304 not modified")
        Left(ApiError("unexpected 304 not modified", Some("FETCH_FAILED")))
      case Right(RssHttpFetch.FetchResult.Modified(result)) =>
        val fetchedAt = Instant.now()
        val bodyHash = sha256Hex(result.bytes)
        RssParser.parse(result.bytes) match
          case Left(msg) =>
            log.warn(
              "feedParse failed url={} resolvedUrl={} bytes={} code={} reason={}",
              urlForLog(url),
              urlForLog(result.resolvedUrl),
              java.lang.Integer.valueOf(result.bytes.length),
              "PARSE_FAILED",
              sanitizeForLog(msg)
            )
            Left(ApiError(msg, Some("PARSE_FAILED")))
          case Right((title, link, items)) =>
            Right(
              ParsedFeedFetch(
                resolvedUrl = result.resolvedUrl,
                title = title,
                titleHint = result.titleHint,
                link = link,
                items = items,
                fetchedAt = fetchedAt,
                etag = result.etag,
                lastModified = result.lastModified,
                bodyHash = bodyHash
              )
            )

  private def resolveDisplayTitle(p: ParsedFeedFetch): Option[String] =
    p.title
      .orElse(p.titleHint)
      .orElse(hostFromRssUrl(p.resolvedUrl).map(_.stripPrefix("www.")).filter(_.nonEmpty))
      .orElse(p.link)

  private def persistFetchedFeed(
      c: java.sql.Connection,
      feedId: UUID,
      title: Option[String],
      link: Option[String],
      items: Seq[JdbcFeedEntryRepository.FeedItemUpsert],
      fetchedAt: Instant
  ): (JdbcFeedEntryRepository.UpsertSummary, List[(UUID, UUID)]) =
    JdbcFeedRepository.updateAfterSuccessfulFetch(c, feedId, title, link, fetchedAt)
    val summary = JdbcFeedEntryRepository.upsertFeedItems(c, feedId, items)
    val affected =
      if summary.changed > 0 then JdbcFeedSubscriptionRepository.listUserSubscriptionsByFeed(c, feedId)
      else Nil
    (summary, affected)

  def fetchInfo(req: FeedInfoRequest): Either[ApiError, FeedInfo] =
    fetchInfo(req, DefaultMaxFeedBytes)

  def fetchInfo(req: FeedInfoRequest, maxFeedBytes: Int): Either[ApiError, FeedInfo] =
    val url = req.url.trim
    if url.isEmpty then Left(ApiError("url is required", Some("VALIDATION")))
    else
      fetchAndParseFeed(url, maxFeedBytes).map(p => FeedInfo(p.resolvedUrl, resolveDisplayTitle(p)))

  def subscribe(ds: DataSource, auth: AuthUser, body: SubscribeRequest): Either[ApiError, UUID] =
    subscribe(ds, auth, body, DefaultMaxFeedBytes)

  def subscribe(
      ds: DataSource,
      auth: AuthUser,
      body: SubscribeRequest,
      maxFeedBytes: Int
  ): Either[ApiError, UUID] =
    val title = body.title.trim
    val url = body.url.trim
    if title.isEmpty then Left(ApiError("title is required", Some("VALIDATION")))
    else if url.isEmpty then Left(ApiError("url is required", Some("VALIDATION")))
    else subscribeInternal(ds, auth, Some(title), url, body.categoryId, maxFeedBytes)

  def subscribeWithDiscoveredTitle(
      ds: DataSource,
      auth: AuthUser,
      url: String,
      categoryId: Option[String] = None,
      maxFeedBytes: Int = DefaultMaxFeedBytes
  ): Either[ApiError, UUID] =
    val trimmedUrl = url.trim
    if trimmedUrl.isEmpty then Left(ApiError("url is required", Some("VALIDATION")))
    else subscribeInternal(ds, auth, None, trimmedUrl, categoryId, maxFeedBytes)

  private def subscribeInternal(
      ds: DataSource,
      auth: AuthUser,
      explicitTitle: Option[String],
      url: String,
      categoryId: Option[String],
      maxFeedBytes: Int
  ): Either[ApiError, UUID] =
    parseCategoryId(categoryId) match
      case Left(e) => Left(e)
      case Right(catOpt) =>
        fetchAndParseFeed(url, maxFeedBytes) match
          case Left(e) => Left(e)
          case Right(parsed) =>
            val effectiveTitle =
              explicitTitle.getOrElse(resolveDisplayTitle(parsed).getOrElse(parsed.resolvedUrl))
            Using.resource(ds.getConnection): c =>
              c.setAutoCommit(false)
              try
                val catMissing = catOpt.exists: cid =>
                  JdbcFeedCategoryRepository.findByIdForUser(c, auth.userId, cid).isEmpty
                if catMissing then
                  c.rollback()
                  Left(ApiError("category not found", Some("NOT_FOUND")))
                else
                  val feedId =
                    JdbcFeedRepository
                      .findIdByRssUrl(c, parsed.resolvedUrl)
                      .getOrElse(JdbcFeedRepository.insertBare(c, parsed.resolvedUrl))
                  if JdbcFeedSubscriptionRepository.userHasFeed(c, auth.userId, feedId) then
                    c.rollback()
                    Left(ApiError("already subscribed", Some("BAD_REQUEST")))
                  else
                    val (_, existingAffected) =
                      persistFetchedFeed(c, feedId, parsed.title, parsed.link, parsed.items, parsed.fetchedAt)
                    val pos = JdbcFeedSubscriptionRepository.nextPosition(c, auth.userId, catOpt)
                    val subId =
                      JdbcFeedSubscriptionRepository.insert(c, auth.userId, feedId, catOpt, effectiveTitle, pos)
                    val affectedSubs = (existingAffected :+ (auth.userId -> subId)).distinct
                    c.commit()
                    press.backend.cache.PressCache.current.feedHttpState.put(
                      feedId,
                      press.backend.cache.FeedHttpState(parsed.etag, parsed.lastModified, Some(parsed.bodyHash))
                    )
                    press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
                    press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscriptions(affectedSubs)
                    UiUpdateNotifier.publishTreeAndEntries(auth.userId, "feed.subscribe")
                    log.debug(
                      "feedSubscribed userId={} subscriptionId={} feedId={}",
                      auth.userId.toString,
                      subId.toString,
                      feedId.toString
                    )
                    Right(subId)
              catch
                case e: Exception =>
                  c.rollback()
                  throw e

  def unsubscribe(ds: DataSource, auth: AuthUser, subscriptionId: UUID): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      val feedIdOpt = JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subscriptionId).map(_.feedId)
      if JdbcFeedSubscriptionRepository.delete(c, auth.userId, subscriptionId) then
        press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
        press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscription(auth.userId, subscriptionId)
        feedIdOpt.foreach(fid => press.backend.cache.PressCache.current.feedHttpState.invalidate(fid))
        UiUpdateNotifier.publishTreeAndEntries(auth.userId, "feed.unsubscribe")
        log.debug(
          "feedUnsubscribed userId={} subscriptionId={} feedId={}",
          auth.userId.toString,
          subscriptionId.toString,
          feedIdOpt.map(_.toString).getOrElse("none")
        )
        Right(())
      else Left(ApiError("subscription not found", Some("NOT_FOUND")))

  def getSubscription(ds: DataSource, auth: AuthUser, subscriptionId: UUID): Either[ApiError, Subscription] =
    Using.resource(ds.getConnection): c =>
      JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subscriptionId) match
        case None => Left(ApiError("subscription not found", Some("NOT_FOUND")))
        case Some(row) =>
          val unread = press.backend.cache.PressCache.current
            .unreadStatsForSubscriptions(auth.userId, List(subscriptionId))(missing =>
              JdbcFeedSubscriptionRepository.unreadStatsBySubscriptions(c, auth.userId, Some(missing))
            )
            .map { case (k, v) => k -> v._1 }
          Right(rowToSubscription(row, unread.getOrElse(subscriptionId, 0)))

  def entries(
      ds: DataSource,
      auth: AuthUser,
      subscriptionId: UUID,
      readType: Option[String],
      newerThan: Option[Long],
      offset: Int,
      limit: Int,
      order: Option[String],
      keywords: Option[String],
      includeContent: Boolean
  ): Either[ApiError, Entries] =
    val rt = readType.getOrElse("ALL").trim
    val ord = order.getOrElse("DESC").trim
    val lim = limit.min(MaxLimit).max(0)
    val off = offset.max(0)
    Using.resource(ds.getConnection): c =>
      JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subscriptionId) match
        case None => Left(ApiError("subscription not found", Some("NOT_FOUND")))
        case Some(sub) =>
          val (rows, hasMore) = JdbcFeedEntryRepository.listEntries(
            c,
            auth.userId,
            EntryScope.Category(List(subscriptionId)),
            rt,
            newerThan,
            off,
            lim + 1,
            ord,
            keywords,
            None,
            None,
            includeContent
          )
          Right(
            Entries(
              name = Some(sub.title),
              feedLink = None,
              message = sub.feedMessage,
              errorCount = Some(sub.errorCount),
              offset = off,
              limit = lim,
              hasMore = hasMore,
              timestamp = System.currentTimeMillis,
              ignoredReadStatus = keywords.exists(_.trim.nonEmpty),
              entries = rows
            )
          )

  def entriesAsRssXml(
      ds: DataSource,
      auth: AuthUser,
      subscriptionId: UUID,
      readType: Option[String],
      newerThan: Option[Long],
      offset: Int,
      limit: Int,
      order: Option[String],
      keywords: Option[String],
      includeContent: Boolean
  ): Either[ApiError, String] =
    val rt = readType.getOrElse("ALL").trim
    val ord = order.getOrElse("DESC").trim
    val lim = limit.min(MaxLimit).max(1)
    val off = offset.max(0)
    Using.resource(ds.getConnection): c =>
      JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subscriptionId) match
        case None => Left(ApiError("subscription not found", Some("NOT_FOUND")))
        case Some(sub) =>
          val (rows, _) = JdbcFeedEntryRepository.listEntries(
            c,
            auth.userId,
            EntryScope.Category(List(subscriptionId)),
            rt,
            newerThan,
            off,
            lim + 1,
            ord,
            keywords,
            None,
            None,
            includeContent
          )
          Right(RssXmlBuilder.build(sub.title, Some(sub.rssUrl), rows))

  private[backend] def effectiveLastRefreshTs(
      feedId: UUID,
      dbTs: Option[Timestamp]
  ): Option[Timestamp] =
    press.backend.cache.PressCache.current
      .effectiveLastRefresh(feedId, dbTs.map(_.toInstant))
      .map(Timestamp.from)

  def flushPendingRefreshTimestamps(ds: DataSource): Int =
    val dirty = press.backend.cache.PressCache.current.drainDirtyRefreshTimestamps()
    if dirty.isEmpty then 0
    else
      Using.resource(ds.getConnection): c =>
        JdbcFeedRepository.batchUpdateLastRefresh(c, dirty)

  final case class FeedRefreshResult(ok: Boolean, entriesChanged: Int)

  def refreshSingleFeed(ds: DataSource, feedId: UUID, rssUrl: String): Boolean =
    refreshSingleFeed(ds, feedId, rssUrl, DefaultMaxFeedBytes)

  def refreshSingleFeed(ds: DataSource, feedId: UUID, rssUrl: String, maxFeedBytes: Int): Boolean =
    refreshSingleFeed(
      ds,
      feedId,
      rssUrl,
      maxFeedBytes,
      priorErrorCount = 1,
      dbLastRefresh = None,
      timestampPersistInterval = Duration.Zero
    )

  def refreshSingleFeed(
      ds: DataSource,
      feedId: UUID,
      rssUrl: String,
      maxFeedBytes: Int,
      priorErrorCount: Int,
      dbLastRefresh: Option[Instant],
      timestampPersistInterval: FiniteDuration
  ): Boolean =
    refreshSingleFeedDetailed(
      ds,
      feedId,
      rssUrl,
      maxFeedBytes,
      priorErrorCount,
      dbLastRefresh,
      timestampPersistInterval
    ).ok

  def refreshSingleFeedDetailed(
      ds: DataSource,
      feedId: UUID,
      rssUrl: String,
      maxFeedBytes: Int,
      priorErrorCount: Int,
      dbLastRefresh: Option[Instant],
      timestampPersistInterval: FiniteDuration
  ): FeedRefreshResult =
    val started = StopWatch.Marker.now
    val metrics = PressMetrics.current
    val cache = press.backend.cache.PressCache.current
    val httpState = cache.feedHttpState.get(feedId)
    val cachedEtag = httpState.flatMap(_.etag)
    val cachedLastMod = httpState.flatMap(_.lastModified)
    val cachedContentHash = httpState.flatMap(_.contentHash)

    def shouldPersistTimestamp(fetchedAt: Instant): Boolean =
      priorErrorCount > 0 ||
        timestampPersistInterval.toMillis <= 0L ||
        cache.lastPersistedRefresh(feedId, dbLastRefresh).forall: lastPersisted =>
          java.time.Duration.between(lastPersisted, fetchedAt).toMillis >= timestampPersistInterval.toMillis

    RssHttpFetch.fetch(rssUrl, maxFeedBytes, cachedEtag, cachedLastMod) match
      case Left(msg) =>
        val failedAt = Instant.now()
        log.warn(
          "refreshSingleFeed fetchFailed feedId={} url={} reason={}",
          feedId.toString,
          urlForLog(rssUrl),
          sanitizeForLog(msg)
        )
        Using.resource(ds.getConnection): c =>
          JdbcFeedRepository.recordFetchFailure(c, feedId, msg)
        cache.recordFeedRefreshInMemory(feedId, failedAt, persistedToDb = true, Some(failedAt))
        metrics.recordFeedRefresh(FeedRefreshOutcome.FetchFailed, started.elapsed)
        FeedRefreshResult(ok = false, entriesChanged = 0)
      case Right(RssHttpFetch.FetchResult.NotModified) =>
        val fetchedAt = Instant.now()
        val persist = shouldPersistTimestamp(fetchedAt)
        if persist then
          Using.resource(ds.getConnection): c =>
            JdbcFeedRepository.recordFetchSuccessTimestamp(c, feedId, fetchedAt)
        cache.recordFeedRefreshInMemory(feedId, fetchedAt, persistedToDb = persist, dbLastRefresh)
        metrics.recordFeedRefresh(FeedRefreshOutcome.NotModified, started.elapsed)
        FeedRefreshResult(ok = true, entriesChanged = 0)
      case Right(RssHttpFetch.FetchResult.Modified(fetched)) =>
        val fetchedAt = Instant.now()
        val fetchedBytes = fetched.bytes.length.toLong
        val newHash = sha256Hex(fetched.bytes)
        if cachedContentHash.contains(newHash) then
          cache.feedHttpState.put(
            feedId,
            press.backend.cache.FeedHttpState(
              fetched.etag.orElse(cachedEtag),
              fetched.lastModified.orElse(cachedLastMod),
              Some(newHash)
            )
          )
          val persist = shouldPersistTimestamp(fetchedAt)
          if persist then
            Using.resource(ds.getConnection): c =>
              JdbcFeedRepository.recordFetchSuccessTimestamp(c, feedId, fetchedAt)
          cache.recordFeedRefreshInMemory(feedId, fetchedAt, persistedToDb = persist, dbLastRefresh)
          metrics.recordFeedRefresh(FeedRefreshOutcome.UnchangedHash, started.elapsed, bytes = fetchedBytes)
          FeedRefreshResult(ok = true, entriesChanged = 0)
        else
          cache.feedHttpState.put(
            feedId,
            press.backend.cache.FeedHttpState(fetched.etag, fetched.lastModified, Some(newHash))
          )
          RssParser.parse(fetched.bytes) match
            case Left(msg) =>
              val failedAt = Instant.now()
              log.warn(
                "refreshSingleFeed parseFailed feedId={} url={} bytes={} reason={}",
                feedId.toString,
                urlForLog(rssUrl),
                java.lang.Long.valueOf(fetchedBytes),
                sanitizeForLog(msg)
              )
              Using.resource(ds.getConnection): c =>
                JdbcFeedRepository.recordFetchFailure(c, feedId, msg)
              cache.recordFeedRefreshInMemory(feedId, failedAt, persistedToDb = true, Some(failedAt))
              metrics.recordFeedRefresh(FeedRefreshOutcome.ParseFailed, started.elapsed, bytes = fetchedBytes)
              FeedRefreshResult(ok = false, entriesChanged = 0)
            case Right((ft, fl, items)) =>
              Using.resource(ds.getConnection): c =>
                c.setAutoCommit(false)
                try
                  val (summary, affectedSubs) = persistFetchedFeed(c, feedId, ft, fl, items, fetchedAt)
                  c.commit()
                  cache.recordFeedRefreshInMemory(feedId, fetchedAt, persistedToDb = true, Some(fetchedAt))
                  if affectedSubs.nonEmpty then
                    cache.invalidateUnreadStatsForSubscriptions(affectedSubs)
                    affectedSubs.map(_._1).distinct.foreach: uid =>
                      UiUpdateNotifier.publishTreeAndEntries(uid, "feed.refresh")
                  metrics.recordFeedRefresh(
                    FeedRefreshOutcome.Updated,
                    started.elapsed,
                    bytes = fetchedBytes,
                    entriesInserted = summary.inserted,
                    entriesUpdated = summary.updated
                  )
                  FeedRefreshResult(ok = true, entriesChanged = summary.changed)
                catch
                  case e: Exception =>
                    c.rollback()
                    metrics.recordFeedRefresh(FeedRefreshOutcome.DbFailed, started.elapsed, bytes = fetchedBytes)
                    log.error("refreshSingleFeed database error feedId={}", feedId.toString, e)
                    throw e

  def refreshAll(ds: DataSource, auth: AuthUser): Either[ApiError, Unit] =
    refreshAll(ds, auth, DefaultMaxFeedBytes)

  def refreshAll(ds: DataSource, auth: AuthUser, maxFeedBytes: Int): Either[ApiError, Unit] =
    val subs =
      Using.resource(ds.getConnection)(c => JdbcFeedSubscriptionRepository.listByUser(c, auth.userId))
    subs.foreach: sub =>
      val _ = refreshSingleFeed(ds, sub.feedId, sub.rssUrl, maxFeedBytes)
    Right(())

  def refreshOne(ds: DataSource, auth: AuthUser, subscriptionId: UUID): Either[ApiError, Unit] =
    refreshOne(ds, auth, subscriptionId, DefaultMaxFeedBytes)

  def refreshOne(
      ds: DataSource,
      auth: AuthUser,
      subscriptionId: UUID,
      maxFeedBytes: Int
  ): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subscriptionId) match
        case None => Left(ApiError("subscription not found", Some("NOT_FOUND")))
        case Some(sub) =>
          val _ = refreshSingleFeed(ds, sub.feedId, sub.rssUrl, maxFeedBytes)
          Right(())

  def faviconPng(ds: DataSource, auth: AuthUser, subscriptionId: UUID): Either[ApiError, Array[Byte]] =
    Using.resource(ds.getConnection): c =>
      JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subscriptionId) match
        case None => Left(ApiError("subscription not found", Some("NOT_FOUND")))
        case Some(sub) =>
          hostFromRssUrl(sub.rssUrl) match
            case None => Left(ApiError("could not derive host for favicon", Some("NOT_FOUND")))
            case Some(host) =>
              val enc = java.net.URLEncoder.encode(host, java.nio.charset.StandardCharsets.UTF_8)
              val url = s"https://www.google.com/s2/favicons?domain=$enc&sz=32"
              ImageHttpFetch.fetchImage(url) match
                case Left(msg) => Left(ApiError(msg, Some("FETCH_FAILED")))
                case Right((bytes, _)) => Right(bytes)

  private def hostFromRssUrl(rssUrl: String): Option[String] =
    try
      val uri = java.net.URI.create(rssUrl.trim)
      Option(uri.getHost).map(_.trim).filter(_.nonEmpty)
    catch case _: Exception => None

  def markFeed(ds: DataSource, auth: AuthUser, req: MarkRequest): Either[ApiError, Unit] =
    ResourceId.parse(req.id) match
      case None => Left(ApiError("invalid subscription id", Some("BAD_REQUEST")))
      case Some(subId) =>
        parseExcludedSubscriptions(req.excludedSubscriptions) match
          case Left(err) => Left(err)
          case Right(excl) =>
            Using.resource(ds.getConnection): c =>
              if JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subId).isEmpty then
                Left(ApiError("subscription not found", Some("NOT_FOUND")))
              else
                JdbcFeedEntryRepository.markScope(
                  c,
                  auth.userId,
                  EntryScope.Category(List(subId)),
                  req.read.getOrElse(true),
                  req.olderThan,
                  req.insertedBefore,
                  req.keywords,
                  excl
                )
                press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscription(auth.userId, subId)
                UiUpdateNotifier.publishTreeAndEntries(auth.userId, "feed.mark")
                Right(())

  def modify(ds: DataSource, auth: AuthUser, body: FeedModificationRequest): Either[ApiError, Unit] =
    modify(ds, auth, body, DefaultMaxFeedBytes)

  def modify(
      ds: DataSource,
      auth: AuthUser,
      body: FeedModificationRequest,
      maxFeedBytes: Int
  ): Either[ApiError, Unit] =
    ResourceId.parse(body.id) match
      case None => Left(ApiError("invalid id", Some("BAD_REQUEST")))
      case Some(subId) =>
        parseCategoryUpdate(body.categoryId) match
          case Left(e) => Left(e)
          case Right(catField) =>
            val subOpt =
              Using.resource(ds.getConnection)(c =>
                JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subId)
              )
            subOpt match
              case None => Left(ApiError("subscription not found", Some("NOT_FOUND")))
              case Some(sub) =>
                val categoryMissing = catField match
                  case Some(Some(cid)) =>
                    Using.resource(ds.getConnection)(c =>
                      JdbcFeedCategoryRepository.findByIdForUser(c, auth.userId, cid).isEmpty
                    )
                  case _ => false
                if categoryMissing then Left(ApiError("category not found", Some("NOT_FOUND")))
                else
                  val urlFetched: Either[ApiError, Option[ParsedFeedFetch]] =
                    body.url match
                      case None => Right(None)
                      case Some(raw) =>
                        val u = raw.trim
                        if u.isEmpty || u == sub.rssUrl.trim then Right(None)
                        else fetchAndParseFeed(u, maxFeedBytes).map(Some(_))
                  urlFetched match
                    case Left(e) => Left(e)
                    case Right(urlOp) =>
                      Using.resource(ds.getConnection): c =>
                        c.setAutoCommit(false)
                        try
                          val subNow = JdbcFeedSubscriptionRepository.findByIdForUser(c, auth.userId, subId)
                          if subNow.isEmpty then
                            c.rollback()
                            Left(ApiError("subscription not found", Some("NOT_FOUND")))
                          else
                            val sn = subNow.get
                            val urlStep: Either[ApiError, Option[(UUID, ParsedFeedFetch, List[(UUID, UUID)])]] = urlOp match
                              case None => Right(None)
                              case Some(parsed) =>
                                val feedId =
                                  JdbcFeedRepository
                                    .findIdByRssUrl(c, parsed.resolvedUrl)
                                    .getOrElse(JdbcFeedRepository.insertBare(c, parsed.resolvedUrl))
                                if sn.feedId != feedId && JdbcFeedSubscriptionRepository.userHasFeed(
                                    c,
                                    auth.userId,
                                    feedId
                                  )
                                then Left(ApiError("already subscribed", Some("BAD_REQUEST")))
                                else
                                  val (_, affected) =
                                    persistFetchedFeed(c, feedId, parsed.title, parsed.link, parsed.items, parsed.fetchedAt)
                                  if feedId != sn.feedId then
                                    JdbcFeedEntryRepository.deleteStatusesForSubscription(c, subId)
                                    if !JdbcFeedSubscriptionRepository.updateFeedId(
                                        c,
                                        auth.userId,
                                        subId,
                                        feedId
                                      )
                                    then Left(ApiError("subscription not found", Some("NOT_FOUND")))
                                    else Right(Some((feedId, parsed, affected)))
                                  else Right(Some((feedId, parsed, affected)))
                            urlStep match
                              case Left(e) =>
                                c.rollback()
                                Left(e)
                              case Right(cachedInfoOpt) =>
                                val rest = applyModify(c, auth.userId, subId, body, catField)
                                rest match
                                  case Left(e) =>
                                    c.rollback()
                                    Left(e)
                                  case Right(()) =>
                                    c.commit()
                                    cachedInfoOpt.foreach: (fid, parsed, affectedSubs) =>
                                      press.backend.cache.PressCache.current.feedHttpState.put(
                                        fid,
                                        press.backend.cache.FeedHttpState(parsed.etag, parsed.lastModified, Some(parsed.bodyHash))
                                      )
                                      if affectedSubs.nonEmpty then
                                        press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscriptions(affectedSubs)
                                    press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
                                    press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscription(auth.userId, subId)
                                    if urlOp.isDefined then
                                      UiUpdateNotifier.publishTreeAndEntries(auth.userId, "feed.modify")
                                    else UiUpdateNotifier.publishTree(auth.userId, "feed.modify")
                                    log.debug(
                                      "feedModified userId={} subscriptionId={}",
                                      auth.userId.toString,
                                      subId.toString
                                    )
                                    Right(())
                        catch
                          case e: Exception =>
                            c.rollback()
                            throw e

  private def applyModify(
      c: java.sql.Connection,
      userId: UUID,
      subId: UUID,
      body: FeedModificationRequest,
      catField: Option[Option[UUID]]
  ): Either[ApiError, Unit] =
    val titleField = body.name.map(_.trim).filter(_.nonEmpty)
    val filterField = subscriptionFilterUpdate(body)
    if !JdbcFeedSubscriptionRepository.updateModify(
        c,
        userId,
        subId,
        titleField,
        catField,
        body.position,
        filterField
      )
    then Left(ApiError("subscription not found", Some("NOT_FOUND")))
    else Right(())

  private def subscriptionFilterUpdate(body: FeedModificationRequest): Option[Option[String]] =
    body.filter match
      case None => None
      case Some(None) => Some(None)
      case Some(Some(raw)) =>
        val t = raw.trim
        if t.isEmpty then Some(None)
        else
          val cleaned = t.filter(ch => ch != '%' && ch != '_' && ch != '\\')
          if cleaned.isEmpty then Some(None)
          else Some(Some(cleaned))

  private[backend] def rowToSubscription(s: SubscriptionRow, unread: Int): Subscription =
    Subscription(
      id = Some(s.id.toString),
      name = Some(s.title),
      feedUrl = Some(s.rssUrl),
      message = s.feedMessage,
      errorCount = Some(s.errorCount),
      lastRefresh = effectiveLastRefreshTs(s.feedId, s.lastRefresh).map(JdbcFeedSubscriptionRepository.tsIso),
      lastForceRefresh = s.lastForceRefresh.map(JdbcFeedSubscriptionRepository.tsIso),
      unread = Some(unread),
      categoryId = s.categoryId.map(_.toString),
      position = Some(s.position),
      filter = s.filter
    )

  private def parseCategoryId(raw: Option[String]): Either[ApiError, Option[UUID]] =
    raw.map(_.trim) match
      case None | Some("") | Some("all") => Right(None)
      case Some(s) =>
        ResourceId.parse(s).toRight(ApiError("invalid categoryId", Some("BAD_REQUEST"))).map(Some(_))

  private def parseCategoryUpdate(raw: Option[String]): Either[ApiError, Option[Option[UUID]]] =
    raw match
      case None => Right(None)
      case Some(s) if s.trim.isEmpty || s.trim == "all" => Right(Some(None))
      case Some(s) =>
        ResourceId.parse(s)
          .toRight(ApiError("invalid categoryId", Some("BAD_REQUEST")))
          .map(cid => Some(Some(cid)))

  private def parseExcludedSubscriptions(raw: Option[List[String]]): Either[ApiError, Option[List[UUID]]] =
    raw match
      case None => Right(None)
      case Some(Nil) => Right(None)
      case Some(items) =>
        val parsed = items.map(ResourceId.parse)
        if parsed.exists(_.isEmpty) then Left(ApiError("invalid excludedSubscriptions", Some("BAD_REQUEST")))
        else Right(Some(parsed.flatten))
