package press.backend.cache

import press.backend.api.AuthUser
import press.backend.api.dto.Settings
import press.backend.config.CacheConfig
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

final class PressCache(val config: CacheConfig):
  val entryContent: LruCache[Long, EntryContentPayload] =
    new LruCache[Long, EntryContentPayload](
      if config.enabled then config.entryContentMax else 0
    )

  val entryGuid: LruCache[(Long, String), Long] =
    new LruCache[(Long, String), Long](
      if config.enabled then config.entryGuidMax else 0
    )

  val feedHttpState: LruCache[Long, FeedHttpState] =
    new LruCache[Long, FeedHttpState](
      if config.enabled then 10000 else 0
    )

  val userSettings: LruCache[Long, Settings] =
    new LruCache[Long, Settings](
      if config.enabled then config.userSettingsMax else 0
    )

  val categoryTree: LruCache[Long, List[CategoryRow]] =
    new LruCache[Long, List[CategoryRow]](
      if config.enabled then config.categoryTreeMax else 0
    )

  val userAuthBasic: LruCache[(String, String), AuthUser] =
    new LruCache[(String, String), AuthUser](
      if config.enabled then config.authCacheMax else 0,
      ttl = Some(config.authCacheTtl)
    )

  val userAuthApiKey: LruCache[String, AuthUser] =
    new LruCache[String, AuthUser](
      if config.enabled then config.authCacheMax else 0
    )

  def invalidateUser(userId: Long): Unit =
    userSettings.invalidate(userId)
    categoryTree.invalidate(userId)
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
    userAuthBasic.invalidateAll()
    userAuthApiKey.invalidateAll()

object PressCache:
  @volatile private var currentInstance: PressCache =
    new PressCache(CacheConfig.disabled)

  def current: PressCache = currentInstance

  def init(config: CacheConfig): Unit =
    currentInstance = new PressCache(config)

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
