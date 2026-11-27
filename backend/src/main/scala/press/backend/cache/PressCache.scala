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

  val unreadStats: LruCache[Long, Map[Long, (Int, Option[Long])]] =
    new LruCache[Long, Map[Long, (Int, Option[Long])]](
      if config.enabled then config.unreadStatsMax else 0,
      ttl = Option.when(config.unreadStatsTtl.toMillis > 0L)(config.unreadStatsTtl),
      metrics = metrics.cacheUnreadStats
    )

  private val unreadStatsLock = new Object
  private var unreadStatsGlobalVersion: Long = 0L
  private val unreadStatsVersions = new java.util.HashMap[Long, Long]()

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

  def unreadStatsOrCompute(
    userId: Long
  )(compute: => Map[Long, (Int, Option[Long])]): Map[Long, (Int, Option[Long])] =
    unreadStats.get(userId) match
      case Some(cached) => cached
      case None =>
        val (globalBefore, userBefore) = unreadStatsLock.synchronized:
          (unreadStatsGlobalVersion, unreadStatsVersions.getOrDefault(userId, 0L))
        val computed = compute
        unreadStatsLock.synchronized:
          if unreadStatsGlobalVersion == globalBefore &&
            unreadStatsVersions.getOrDefault(userId, 0L) == userBefore
          then unreadStats.put(userId, computed)
        computed

  def invalidateUnreadStats(userId: Long): Unit =
    unreadStatsLock.synchronized:
      val next = unreadStatsVersions.getOrDefault(userId, 0L) + 1L
      val _ = unreadStatsVersions.put(userId, next)
      unreadStats.invalidate(userId)

  def invalidateUnreadStatsForUsers(userIds: Iterable[Long]): Unit =
    unreadStatsLock.synchronized:
      userIds.foreach: uid =>
        val next = unreadStatsVersions.getOrDefault(uid, 0L) + 1L
        val _ = unreadStatsVersions.put(uid, next)
        unreadStats.invalidate(uid)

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

  def clearAll(): Unit =
    entryContent.invalidateAll()
    entryGuid.invalidateAll()
    feedHttpState.invalidateAll()
    userSettings.invalidateAll()
    categoryTree.invalidateAll()
    unreadStatsLock.synchronized:
      unreadStatsGlobalVersion += 1L
      unreadStatsVersions.clear()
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
