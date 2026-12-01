package press.backend.cache

import press.backend.api.AuthUser
import press.backend.api.dto.Settings
import press.backend.config.CacheConfig
import press.backend.metrics.PressMetrics
import press.backend.repository.jdbc.JdbcFeedCategoryRepository.CategoryRow

final case class EntryContentPayload(
  title: Option[String],
  content: Option[String],
  contentMime: Option[String]
)

final case class FeedHttpState(
  etag: Option[String],
  lastModified: Option[String],
  contentHash: Option[String] = None
)

final case class FeedRefreshTimestamp(
  lastRefresh: java.time.Instant,
  lastPersistedAt: Option[java.time.Instant],
  dirty: Boolean
)

final class PressCache(val config: CacheConfig, val metrics: PressMetrics = PressMetrics.current):
  val entryContent: LruCache[Long, EntryContentPayload] =
    new LruCache[Long, EntryContentPayload](
      if config.enabled then config.entryContentMax else 0,
      metrics = metrics.cacheEntryContent
    )

  val entryGuid: LruCache[(Long, String), Long] =
    new LruCache[(Long, String), Long](
      if config.enabled then config.entryGuidMax else 0,
      metrics = metrics.cacheEntryGuid
    )

  val feedHttpState: LruCache[Long, FeedHttpState] =
    new LruCache[Long, FeedHttpState](
      if config.enabled then 10000 else 0,
      metrics = metrics.cacheFeedHttpState
    )

  val userSettings: LruCache[Long, Settings] =
    new LruCache[Long, Settings](
      if config.enabled then config.userSettingsMax else 0,
      metrics = metrics.cacheUserSettings
    )

  val categoryTree: LruCache[Long, List[CategoryRow]] =
    new LruCache[Long, List[CategoryRow]](
      if config.enabled then config.categoryTreeMax else 0,
      metrics = metrics.cacheCategoryTree
    )

  val unreadStats: LruCache[(Long, Long), (Int, Option[Long])] =
    new LruCache[(Long, Long), (Int, Option[Long])](
      if config.enabled then config.unreadStatsMax else 0,
      ttl = Option.when(config.unreadStatsTtl.toMillis > 0L)(config.unreadStatsTtl),
      metrics = metrics.cacheUnreadStats
    )

  private val unreadStatsLock = new Object
  private var unreadStatsGlobalVersion: Long = 0L
  private val unreadStatsUserVersions = new java.util.HashMap[Long, Long]()
  private val unreadStatsSubVersions = new java.util.HashMap[(Long, Long), Long]()
  private val feedRefreshTimestamps = new java.util.concurrent.ConcurrentHashMap[Long, FeedRefreshTimestamp]()

  val userAuthBasic: LruCache[(String, String), AuthUser] =
    new LruCache[(String, String), AuthUser](
      if config.enabled then config.authCacheMax else 0,
      ttl = Some(config.authCacheTtl),
      metrics = metrics.cacheAuthBasic
    )

  val userAuthApiKey: LruCache[String, AuthUser] =
    new LruCache[String, AuthUser](
      if config.enabled then config.authCacheMax else 0,
      metrics = metrics.cacheAuthApiKey
    )

  def categoriesForUser(userId: Long)(compute: => List[CategoryRow]): List[CategoryRow] =
    categoryTree.get(userId) match
      case Some(cs) => cs
      case None =>
        val cs = compute
        categoryTree.put(userId, cs)
        cs

  def unreadStatsForSubscriptions(
    userId: Long,
    subscriptionIds: Seq[Long]
  )(
    computeMissing: List[Long] => Map[Long, (Int, Option[Long])]
  ): Map[Long, (Int, Option[Long])] =
    val uniqueIds = subscriptionIds.distinct.toList
    if uniqueIds.isEmpty then Map.empty
    else
      val hits = Map.newBuilder[Long, (Int, Option[Long])]
      val missing = List.newBuilder[Long]
      uniqueIds.foreach: sid =>
        unreadStats.get((userId, sid)) match
          case Some(v) => hits += (sid -> v)
          case None => missing += sid
      val missingIds = missing.result()
      if missingIds.isEmpty then hits.result()
      else
        val (globalBefore, userBefore, subVersionsBefore) = unreadStatsLock.synchronized:
          val subsMap = missingIds.map(sid => sid -> unreadStatsSubVersions.getOrDefault((userId, sid), 0L)).toMap
          (unreadStatsGlobalVersion, unreadStatsUserVersions.getOrDefault(userId, 0L), subsMap)
        val computed = computeMissing(missingIds)
        unreadStatsLock.synchronized:
          if unreadStatsGlobalVersion == globalBefore &&
            unreadStatsUserVersions.getOrDefault(userId, 0L) == userBefore
          then
            missingIds.foreach: sid =>
              if unreadStatsSubVersions.getOrDefault((userId, sid), 0L) == subVersionsBefore(sid) then
                unreadStats.put((userId, sid), computed.getOrElse(sid, (0, None)))
        missingIds.foreach: sid =>
          hits += (sid -> computed.getOrElse(sid, (0, None)))
        hits.result()

  def invalidateUnreadStats(userId: Long): Unit =
    unreadStatsLock.synchronized:
      val next = unreadStatsUserVersions.getOrDefault(userId, 0L) + 1L
      val _ = unreadStatsUserVersions.put(userId, next)
      unreadStats.invalidateIf((k, _) => k._1 == userId)

  def invalidateUnreadStatsForSubscription(userId: Long, subscriptionId: Long): Unit =
    unreadStatsLock.synchronized:
      val key = (userId, subscriptionId)
      val next = unreadStatsSubVersions.getOrDefault(key, 0L) + 1L
      val _ = unreadStatsSubVersions.put(key, next)
      unreadStats.invalidate(key)

  def invalidateUnreadStatsForSubscriptions(pairs: Iterable[(Long, Long)]): Unit =
    unreadStatsLock.synchronized:
      pairs.foreach: key =>
        val next = unreadStatsSubVersions.getOrDefault(key, 0L) + 1L
        val _ = unreadStatsSubVersions.put(key, next)
        unreadStats.invalidate(key)

  def invalidateUnreadStatsForUsers(userIds: Iterable[Long]): Unit =
    unreadStatsLock.synchronized:
      userIds.foreach: uid =>
        val next = unreadStatsUserVersions.getOrDefault(uid, 0L) + 1L
        val _ = unreadStatsUserVersions.put(uid, next)
        unreadStats.invalidateIf((k, _) => k._1 == uid)

  def invalidateUser(userId: Long): Unit =
    userSettings.invalidate(userId)
    categoryTree.invalidate(userId)
    invalidateUnreadStats(userId)
    invalidateUserAuth(userId)

  def invalidateUserAuth(userId: Long): Unit =
    userAuthBasic.invalidateIf((_, u) => u.userId == userId)
    userAuthApiKey.invalidateIf((_, u) => u.userId == userId)

  def invalidateUserSettings(userId: Long): Unit =
    userSettings.invalidate(userId)

  def invalidateCategoryTree(userId: Long): Unit =
    categoryTree.invalidate(userId)

  def effectiveLastRefresh(feedId: Long, dbLastRefresh: Option[java.time.Instant]): Option[java.time.Instant] =
    val mem = Option(feedRefreshTimestamps.get(feedId)).map(_.lastRefresh)
    (dbLastRefresh, mem) match
      case (Some(a), Some(b)) => Some(if b.isAfter(a) then b else a)
      case (a, b) => a.orElse(b)

  def lastPersistedRefresh(feedId: Long, dbLastRefresh: Option[java.time.Instant]): Option[java.time.Instant] =
    val mem = Option(feedRefreshTimestamps.get(feedId)).flatMap(_.lastPersistedAt)
    (dbLastRefresh, mem) match
      case (Some(a), Some(b)) => Some(if b.isAfter(a) then b else a)
      case (a, b) => a.orElse(b)

  def recordFeedRefreshInMemory(
    feedId: Long,
    fetchedAt: java.time.Instant,
    persistedToDb: Boolean,
    dbLastRefresh: Option[java.time.Instant]
  ): Unit =
    val _ = feedRefreshTimestamps.compute(
      feedId,
      (_, prev) =>
        val priorPersisted = Option(prev).flatMap(_.lastPersistedAt).orElse(dbLastRefresh)
        if persistedToDb then FeedRefreshTimestamp(fetchedAt, Some(fetchedAt), dirty = false)
        else FeedRefreshTimestamp(fetchedAt, priorPersisted, dirty = true)
    )

  def drainDirtyRefreshTimestamps(): List[(Long, java.time.Instant)] =
    val out = List.newBuilder[(Long, java.time.Instant)]
    val it = feedRefreshTimestamps.entrySet().iterator()
    while it.hasNext do
      val entry = it.next()
      val v = entry.getValue
      if v.dirty then
        val fid = entry.getKey
        val _ = feedRefreshTimestamps.computeIfPresent(
          fid,
          (_, cur) =>
            if cur.dirty && !cur.lastRefresh.isAfter(v.lastRefresh) then
              FeedRefreshTimestamp(cur.lastRefresh, Some(cur.lastRefresh), dirty = false)
            else cur
        )
        out += (fid -> v.lastRefresh)
    out.result()

  def pendingDirtyRefreshCount: Int =
    var n = 0
    val it = feedRefreshTimestamps.values().iterator()
    while it.hasNext do
      if it.next().dirty then n += 1
    n

  def clearAll(): Unit =
    entryContent.invalidateAll()
    entryGuid.invalidateAll()
    feedHttpState.invalidateAll()
    feedRefreshTimestamps.clear()
    userSettings.invalidateAll()
    categoryTree.invalidateAll()
    unreadStatsLock.synchronized:
      unreadStatsGlobalVersion += 1L
      unreadStatsUserVersions.clear()
      unreadStatsSubVersions.clear()
      unreadStats.invalidateAll()
    userAuthBasic.invalidateAll()
    userAuthApiKey.invalidateAll()

object PressCache:
  @volatile private var currentInstance: PressCache =
    new PressCache(CacheConfig.disabled)

  def current: PressCache = currentInstance

  def init(config: CacheConfig): PressCache =
    init(config, PressMetrics.current)

  def init(config: CacheConfig, metrics: PressMetrics): PressCache =
    val next = new PressCache(config, metrics)
    currentInstance = next
    next

  def resetForTest(): Unit =
    currentInstance = new PressCache(
      new CacheConfig(
        enabled = true,
        entryContentMax = 100,
        entryGuidMax = 100,
        userSettingsMax = 100,
        categoryTreeMax = 100,
        authCacheMax = 100,
        authCacheTtl = scala.concurrent.duration.DurationInt(5).minutes
      )
    )
