package press.backend.cache

import com.typesafe.config.ConfigFactory
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.AuthUser
import press.backend.api.dto.{AddCategoryRequest, InitialSetupRequest, ProfileModificationRequest, Settings}
import press.backend.config.AppConfig
import press.backend.db.{DataSourceBuilder, SchemaMigrationRunner}
import press.backend.repository.jdbc.{JdbcFeedCategoryRepository, JdbcFeedEntryRepository, JdbcFeedRepository, JdbcUserRepository, JdbcUserSettingsRepository}
import press.backend.service.{CategoryService, InitialSetupService, UserProfileService, UserSettingsService}

import scala.util.Using

@RunWith(classOf[JUnitRunner])
final class PressCacheIntegrationSpec extends AnyFunSuite, Matchers:

  private def testConfig(memName: String): (AppConfig, javax.sql.DataSource) =
    val cfg = AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "jdbc:h2:mem:${memName};DB_CLOSE_DELAY=-1"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = true
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        cache {
          enabled = true
          entry-content-max = 1000
          entry-guid-max = 1000
          user-settings-max = 100
          category-tree-max = 100
          auth-cache-max = 100
          auth-cache-ttl = 5m
        }
      }""")
        .resolve()
    )
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    PressCache.init(cfg.cache)
    (cfg, ds)

  test("user settings are cached on get and invalidated on save"):
    val (cfg, ds) = testConfig("press_cache_settings")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("admin", "secret1234", "admin@press.local")) shouldBe Right(())

    val auth = AuthUser(1L, "admin", isAdmin = true, passwordChangeRequired = false)

    // First get: loads from DB and caches
    val s1 = UserSettingsService.get(ds, auth)
    PressCache.current.userSettings.get(auth.userId) shouldBe Some(s1)

    // Direct database modification under the hood
    Using.resource(ds.getConnection): c =>
      val st = c.prepareStatement("UPDATE user_settings SET scroll_speed = 999 WHERE user_id = ?")
      st.setLong(1, auth.userId)
      st.executeUpdate()

    // Second get: returns cached value, ignoring out-of-band DB mutation
    val sCached = UserSettingsService.get(ds, auth)
    sCached.scrollSpeed shouldBe s1.scrollSpeed

    // Save via UserSettingsService: invalidates cache
    val newSettings = s1.copy(scrollSpeed = Some(42))
    UserSettingsService.save(ds, auth, newSettings) shouldBe Right(())
    PressCache.current.userSettings.get(auth.userId) shouldBe None

    // Third get: loads updated settings from DB and re-caches
    val sUpdated = UserSettingsService.get(ds, auth)
    sUpdated.scrollSpeed shouldBe Some(42)
    PressCache.current.userSettings.get(auth.userId) shouldBe Some(sUpdated)

  test("category tree is cached and invalidated on category mutations"):
    val (cfg, ds) = testConfig("press_cache_categories")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("user1", "secret1234", "user1@press.local")) shouldBe Right(())
    val auth = AuthUser(1L, "user1", isAdmin = true, passwordChangeRequired = false)

    // First getTree caches category rows
    val tree1 = CategoryService.getTree(ds, auth)
    tree1.children shouldBe empty
    PressCache.current.categoryTree.get(auth.userId) shouldBe defined

    // Add a category: cache should be invalidated
    val addResult = CategoryService.addCategory(ds, auth, AddCategoryRequest("Tech", None))
    addResult shouldBe a[Right[?, ?]]
    PressCache.current.categoryTree.get(auth.userId) shouldBe None

    // Subsequent getTree should reflect the newly added category
    val tree2 = CategoryService.getTree(ds, auth)
    tree2.children.map(_.name) should contain("Tech")
    PressCache.current.categoryTree.get(auth.userId) shouldBe defined

  test("entry GUID and content are cached on feed items upsert"):
    val (cfg, ds) = testConfig("press_cache_entries")
    val feedId = Using.resource(ds.getConnection): c =>
      JdbcFeedRepository.insertBare(c, "https://example.com/rss.xml")

    val items = Seq(
      JdbcFeedEntryRepository.FeedItemUpsert(
        guid = "item-1",
        url = Some("https://example.com/item-1"),
        author = Some("Alice"),
        published = None,
        title = Some("Title 1"),
        content = Some("<p>Hello World</p>"),
        contentMime = Some("text/html")
      )
    )

    Using.resource(ds.getConnection): c =>
      JdbcFeedEntryRepository.upsertFeedItems(c, feedId, items)

    // Verify GUID cache is populated
    val entryIdOpt = PressCache.current.entryGuid.get((feedId, "item-1"))
    entryIdOpt shouldBe defined
    val entryId = entryIdOpt.get

    // Verify content cache is populated
    val contentOpt = PressCache.current.entryContent.get(entryId)
    contentOpt shouldBe defined
    contentOpt.get.title shouldBe Some("Title 1")
    contentOpt.get.content shouldBe Some("<p>Hello World</p>")

  test("user auth cache invalidates on password update"):
    val (cfg, ds) = testConfig("press_cache_auth")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("authuser", "oldpassword123", "authuser@press.local")) shouldBe Right(())
    val auth = AuthUser(1L, "authuser", isAdmin = true, passwordChangeRequired = false)

    // Pre-populate auth cache entry
    PressCache.current.userAuthBasic.put(("authuser", "oldpassword123"), auth)
    PressCache.current.userAuthApiKey.put("api-key-123", auth)
    PressCache.current.userAuthBasic.get(("authuser", "oldpassword123")) shouldBe defined

    // Update password via UserProfileService
    val updateReq = ProfileModificationRequest(
      email = None,
      currentPassword = "oldpassword123",
      newPassword = Some("newpassword123"),
      newApiKey = None,
      clearReaderApiPassword = None,
      generateReaderApiPassword = None
    )
    UserProfileService.save(ds, cfg, auth, updateReq) shouldBe a[Right[?, ?]]

    // Auth caches should have been cleared
    PressCache.current.userAuthBasic.get(("authuser", "oldpassword123")) shouldBe None
    PressCache.current.userAuthApiKey.get("api-key-123") shouldBe None

  test("feedHttpState caches and invalidates etag, last-modified, and content-hash"):
    PressCache.resetForTest()
    val feedId = 42L
    val state = press.backend.cache.FeedHttpState(
      Some("\"etag-abc\""),
      Some("Sun, 04 Oct 2026 12:00:00 GMT"),
      Some("abc123sha256hash")
    )
    PressCache.current.feedHttpState.put(feedId, state)
    PressCache.current.feedHttpState.get(feedId) shouldBe Some(state)
    PressCache.current.feedHttpState.invalidate(feedId)
    PressCache.current.feedHttpState.get(feedId) shouldBe None
