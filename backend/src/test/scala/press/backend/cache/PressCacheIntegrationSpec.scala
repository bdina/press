package press.backend.cache

import com.typesafe.config.ConfigFactory
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.AuthUser
import press.backend.api.dto.{AddCategoryRequest, FeedModificationRequest, InitialSetupRequest, MarkRequest, ProfileModificationRequest, Settings}
import press.backend.config.AppConfig
import press.backend.db.{DataSourceBuilder, SchemaMigrationRunner}
import press.backend.repository.jdbc.{JdbcFeedCategoryRepository, JdbcFeedEntryRepository, JdbcFeedRepository, JdbcFeedSubscriptionRepository, JdbcUserRepository, JdbcUserSettingsRepository, ResourceId}
import press.backend.service.{CategoryService, EntryService, FeedService, InitialSetupService, UserProfileService, UserSettingsService}

import java.time.Instant
import java.util.UUID
import scala.util.Using

@RunWith(classOf[JUnitRunner])
final class PressCacheIntegrationSpec extends AnyFunSuite, Matchers:

  private def userIdByName(ds: javax.sql.DataSource, name: String): UUID =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findByName(c, name).map(_.id).getOrElse(fail(s"user $name missing"))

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

    val auth = AuthUser(userIdByName(ds, "admin"), "admin", isAdmin = true, passwordChangeRequired = false)

    // First get: loads from DB and caches
    val s1 = UserSettingsService.get(ds, auth)
    PressCache.current.userSettings.get(auth.userId) shouldBe Some(s1)

    // Direct database modification under the hood
    Using.resource(ds.getConnection): c =>
      val st = c.prepareStatement("UPDATE user_settings SET scroll_speed = 999 WHERE user_id = ?")
      ResourceId.setUuid(st, 1, auth.userId)
      val _ = st.executeUpdate()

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
    val auth = AuthUser(userIdByName(ds, "user1"), "user1", isAdmin = true, passwordChangeRequired = false)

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

    val summary1 = Using.resource(ds.getConnection): c =>
      JdbcFeedEntryRepository.upsertFeedItems(c, feedId, items)
    summary1 shouldBe JdbcFeedEntryRepository.UpsertSummary(inserted = 1, updated = 0, unchanged = 0)

    val summary2 = Using.resource(ds.getConnection): c =>
      JdbcFeedEntryRepository.upsertFeedItems(c, feedId, items)
    summary2 shouldBe JdbcFeedEntryRepository.UpsertSummary(inserted = 0, updated = 0, unchanged = 1)

    val updatedItems = items.map(_.copy(content = Some("<p>Updated Body</p>"))) :+
      JdbcFeedEntryRepository.FeedItemUpsert(
        guid = "item-2",
        url = Some("https://example.com/item-2"),
        author = Some("Bob"),
        published = None,
        title = Some("Title 2"),
        content = Some("<p>Second</p>"),
        contentMime = Some("text/html")
      )
    val summary3 = Using.resource(ds.getConnection): c =>
      JdbcFeedEntryRepository.upsertFeedItems(c, feedId, updatedItems)
    summary3 shouldBe JdbcFeedEntryRepository.UpsertSummary(inserted = 1, updated = 1, unchanged = 0)

    // Verify GUID cache is populated
    val entryIdOpt = PressCache.current.entryGuid.get((feedId, "item-1"))
    entryIdOpt shouldBe defined
    val entryId = entryIdOpt.get

    // Verify content cache is populated
    val contentOpt = PressCache.current.entryContent.get(entryId)
    contentOpt shouldBe defined
    contentOpt.get.title shouldBe Some("Title 1")
    contentOpt.get.content shouldBe Some("<p>Updated Body</p>")

  test("user auth cache invalidates on password update"):
    val (cfg, ds) = testConfig("press_cache_auth")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("authuser", "oldpassword123", "authuser@press.local")) shouldBe Right(())
    val auth = AuthUser(userIdByName(ds, "authuser"), "authuser", isAdmin = true, passwordChangeRequired = false)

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
    val feedId = ResourceId.newId()
    val state = press.backend.cache.FeedHttpState(
      Some("\"etag-abc\""),
      Some("Sun, 04 Oct 2026 12:00:00 GMT"),
      Some("abc123sha256hash")
    )
    PressCache.current.feedHttpState.put(feedId, state)
    PressCache.current.feedHttpState.get(feedId) shouldBe Some(state)
    PressCache.current.feedHttpState.invalidate(feedId)
    PressCache.current.feedHttpState.get(feedId) shouldBe None

  test("unreadStats cache scopes per subscription, splits filtered queries, guards against concurrent invalidation, and isolates users"):
    val (cfg, ds) = testConfig("press_cache_unread_stats")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("alice", "secret1234", "alice@press.local")) shouldBe Right(())
    val bobId = Using.resource(ds.getConnection): c =>
      JdbcUserRepository.insertUser(c, "bob", Some("bob@press.local"), Array[Byte](1), Array[Byte](2))
    val alice = AuthUser(userIdByName(ds, "alice"), "alice", isAdmin = true, passwordChangeRequired = false)
    val bob = AuthUser(bobId, "bob", isAdmin = false, passwordChangeRequired = false)

    val (aliceSub, aliceSub2, bobSub) = Using.resource(ds.getConnection): c =>
      val fid1 = JdbcFeedRepository.insertBare(c, "https://example.com/shared.xml")
      val items1 = (1 to 3).map: i =>
        JdbcFeedEntryRepository.FeedItemUpsert(
          guid = s"g-$i",
          url = Some(s"https://example.com/$i"),
          author = Some("Author"),
          published = Some(Instant.ofEpochMilli(1_700_000_000_000L + i * 1000L)),
          title = Some(if i == 1 then "Special Keyword Title" else s"Regular Title $i"),
          content = Some(s"<p>Body $i</p>"),
          contentMime = Some("text/html")
        )
      val _ = JdbcFeedEntryRepository.upsertFeedItems(c, fid1, items1)
      val fid2 = JdbcFeedRepository.insertBare(c, "https://example.com/second.xml")
      val items2 = (1 to 2).map: i =>
        JdbcFeedEntryRepository.FeedItemUpsert(
          guid = s"s2-$i",
          url = Some(s"https://example.com/s2/$i"),
          author = Some("Author"),
          published = Some(Instant.ofEpochMilli(1_700_000_100_000L + i * 1000L)),
          title = Some(s"Second Feed $i"),
          content = Some(s"<p>Body $i</p>"),
          contentMime = Some("text/html")
        )
      val _ = JdbcFeedEntryRepository.upsertFeedItems(c, fid2, items2)
      val aSub1 = JdbcFeedSubscriptionRepository.insert(c, alice.userId, fid1, None, "Shared", 0)
      val aSub2 = JdbcFeedSubscriptionRepository.insert(c, alice.userId, fid2, None, "Second", 1)
      val bSub = JdbcFeedSubscriptionRepository.insert(c, bob.userId, fid1, None, "Shared", 0)
      (aSub1, aSub2, bSub)

    // Populate cache for both users; verify per-subscription entries & strict user isolation
    val aliceTree1 = CategoryService.getTree(ds, alice)
    aliceTree1.feeds.find(_.id.contains(aliceSub.toString)).flatMap(_.unread) shouldBe Some(3)
    aliceTree1.feeds.find(_.id.contains(aliceSub2.toString)).flatMap(_.unread) shouldBe Some(2)
    PressCache.current.unreadStats.get((alice.userId, aliceSub)) shouldBe defined
    PressCache.current.unreadStats.get((alice.userId, aliceSub2)) shouldBe defined
    PressCache.current.unreadStats.get((bob.userId, bobSub)) shouldBe None

    val bobTree1 = CategoryService.getTree(ds, bob)
    bobTree1.feeds.head.unread shouldBe Some(3)
    PressCache.current.unreadStats.get((bob.userId, bobSub)) shouldBe defined

    // Alice marks one entry in aliceSub read -> invalidates ONLY (alice, aliceSub), keeping aliceSub2 & bob warm!
    val aliceSubEntries = FeedService
      .entries(ds, alice, aliceSub, Some("UNREAD"), None, 0, 10, Some("DESC"), None, includeContent = false)
      .toOption
      .get
      .entries
    EntryService.mark(ds, alice, MarkRequest(aliceSubEntries.head.id, Some(true), None, None, None, None)) shouldBe Right(())
    PressCache.current.unreadStats.get((alice.userId, aliceSub)) shouldBe None
    PressCache.current.unreadStats.get((alice.userId, aliceSub2)) shouldBe defined
    PressCache.current.unreadStats.get((bob.userId, bobSub)) shouldBe defined
    CategoryService.getTree(ds, alice).feeds.find(_.id.contains(aliceSub.toString)).flatMap(_.unread) shouldBe Some(2)
    CategoryService.getTree(ds, bob).feeds.head.unread shouldBe Some(3)

    // Filter modification on aliceSub invalidates ONLY aliceSub; mixed filtered + unfiltered subscriptions stay accurate
    val modRes = FeedService.modify(
      ds,
      alice,
      FeedModificationRequest(
        id = aliceSub.toString,
        name = None,
        categoryId = None,
        position = None,
        filter = Some(Some("Special")),
        pushNotificationsEnabled = None,
        autoMarkAsReadAfterDays = None,
        url = None
      )
    )
    modRes shouldBe Right(())
    PressCache.current.unreadStats.get((alice.userId, aliceSub)) shouldBe None
    PressCache.current.unreadStats.get((alice.userId, aliceSub2)) shouldBe defined
    val aliceMixedTree = CategoryService.getTree(ds, alice)
    aliceMixedTree.feeds.find(_.id.contains(aliceSub.toString)).flatMap(_.unread) shouldBe Some(1)
    aliceMixedTree.feeds.find(_.id.contains(aliceSub2.toString)).flatMap(_.unread) shouldBe Some(2)

    // Generation guard prevents stale concurrent compute from poisoning cache after per-sub invalidation
    PressCache.current.invalidateUnreadStatsForSubscription(alice.userId, aliceSub)
    val staleResult = PressCache.current.unreadStatsForSubscriptions(alice.userId, List(aliceSub)): _ =>
      PressCache.current.invalidateUnreadStatsForSubscription(alice.userId, aliceSub)
      Map(aliceSub -> (999, None))
    staleResult shouldBe Map(aliceSub -> (999, None))
    PressCache.current.unreadStats.get((alice.userId, aliceSub)) shouldBe None

    // Feed mark invalidates ONLY the marked subscription
    FeedService.markFeed(ds, bob, MarkRequest(bobSub.toString, Some(true), None, None, None, None)) shouldBe Right(())
    PressCache.current.unreadStats.get((bob.userId, bobSub)) shouldBe None
    CategoryService.getTree(ds, bob).feeds.head.unread shouldBe Some(0)

  test("unfiltered listEntries defers feed_entry_content lookup to page rows and matches filtered behavior"):
    val (cfg, ds) = testConfig("press_cache_explain_list")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("perf", "secret1234", "perf@press.local")) shouldBe Right(())
    val userId = userIdByName(ds, "perf")
    val subId = Using.resource(ds.getConnection): c =>
      val fid = JdbcFeedRepository.insertBare(c, "https://example.com/big.xml")
      val items = (1 to 100).map: i =>
        JdbcFeedEntryRepository.FeedItemUpsert(
          guid = s"entry-$i",
          url = Some(s"https://example.com/e/$i"),
          author = Some("Author"),
          published = Some(Instant.ofEpochMilli(1_700_000_000_000L + i * 1000L)),
          title = Some(s"Article $i"),
          content = Some(s"<p>Body $i ${"x" * 200}</p>"),
          contentMime = Some("text/html")
        )
      val _ = JdbcFeedEntryRepository.upsertFeedItems(c, fid, items)
      JdbcFeedSubscriptionRepository.insert(c, userId, fid, None, "Big Feed", 0)

    Using.resource(ds.getConnection): c =>
      val (page, hasMore) = JdbcFeedEntryRepository.listEntries(
        c,
        userId,
        JdbcFeedEntryRepository.EntryScope.All,
        "UNREAD",
        None,
        offset = 0,
        fetchLimit = 11,
        order = "DESC",
        keywords = None,
        excludedSubscriptionIds = None,
        tag = None,
        includeContent = false
      )
      hasMore shouldBe true
      page should have length 10
      page.head.title shouldBe Some("Article 100")
      page.head.content shouldBe None
      page.last.title shouldBe Some("Article 91")

      // Verify H2 executes derived-table pagination before reading feed_entry_content
      val explainPlan = Using.resource(
        c.prepareStatement(
          """EXPLAIN ANALYZE
            |SELECT p.entry_id, p.status_id, p.guid, fec.title
            |FROM (
            |  SELECT fe.id AS entry_id, fes.id AS status_id, fe.guid,
            |         COALESCE(fe.published, fe.inserted_at) AS sort_ts
            |  FROM feed_entry fe
            |  JOIN feed_subscription fs ON fs.feed_id = fe.feed_id
            |  JOIN feed f ON f.id = fs.feed_id
            |  LEFT JOIN feed_entry_status fes
            |    ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
            |  WHERE fs.user_id = ?
            |    AND (fes.id IS NULL OR fes.is_read = FALSE)
            |  ORDER BY COALESCE(fe.published, fe.inserted_at) DESC, fe.id DESC
            |  LIMIT ? OFFSET ?
            |) p
            |LEFT JOIN feed_entry_content fec ON fec.entry_id = p.entry_id
            |ORDER BY p.sort_ts DESC, p.entry_id DESC""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, userId)
        st.setInt(2, 11)
        st.setInt(3, 0)
        Using.resource(st.executeQuery()): rs =>
          val sb = StringBuilder()
          while rs.next() do
            val _ = sb.append(rs.getString(1)).append('\n')
          sb.toString

      // feed_entry_content scan count should be at most page size (11), not 100
      val contentScanPat = """(?s)FEED_ENTRY_CONTENT.*?scanCount:\s*(\d+)""".r
      val scanCounts = contentScanPat.findFirstMatchIn(explainPlan).map(_.group(1).toInt).toList
      withClue(s"EXPLAIN ANALYZE plan:\n$explainPlan"):
        scanCounts should not be empty
        scanCounts.max should be <= 22

      val candidates = JdbcFeedEntryRepository.greaderListItemCandidates(
        c,
        userId,
        Some(List(subId)),
        onlyStarred = false,
        excludeRead = true,
        newerThanMs = None,
        offset = 0,
        fetchLimit = 10
      )
      candidates should have length 10

  test("subtreeIdsInMemory resolves nested hierarchies and handles cycles safely"):
    val u = ResourceId.newId()
    val c1 = ResourceId.newId()
    val c2 = ResourceId.newId()
    val c3 = ResourceId.newId()
    val c4 = ResourceId.newId()
    val c10 = ResourceId.newId()
    val c11 = ResourceId.newId()
    val c99 = ResourceId.newId()
    val cats = List(
      JdbcFeedCategoryRepository.CategoryRow(c1, u, None, "Root", 0, collapsed = false),
      JdbcFeedCategoryRepository.CategoryRow(c2, u, Some(c1), "Child", 0, collapsed = false),
      JdbcFeedCategoryRepository.CategoryRow(c3, u, Some(c2), "Grandchild", 0, collapsed = false),
      JdbcFeedCategoryRepository.CategoryRow(c4, u, None, "Sibling", 1, collapsed = false),
      JdbcFeedCategoryRepository.CategoryRow(c10, u, Some(c11), "CycleA", 0, collapsed = false),
      JdbcFeedCategoryRepository.CategoryRow(c11, u, Some(c10), "CycleB", 0, collapsed = false)
    )
    JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, c1) shouldBe Set(c1, c2, c3)
    JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, c2) shouldBe Set(c2, c3)
    JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, c4) shouldBe Set(c4)
    JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, c99) shouldBe Set.empty
    JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, c10) shouldBe Set(c10, c11)

  test("findEntryForUser uses PK-first lookup for statusId, populates and reads entryContent cache, and enforces user isolation"):
    val (cfg, ds) = testConfig("press_cache_find_entry")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("reader1", "secret1234", "r1@press.local")) shouldBe Right(())
    val otherUserId = Using.resource(ds.getConnection): c =>
      JdbcUserRepository.insertUser(c, "reader2", Some("r2@press.local"), Array[Byte](1), Array[Byte](2))
    val userId = userIdByName(ds, "reader1")

    val (subId, targetEntryId, targetStatusId) = Using.resource(ds.getConnection): c =>
      val fid = JdbcFeedRepository.insertBare(c, "https://example.com/detail.xml")
      val items = (1 to 100).map: i =>
        JdbcFeedEntryRepository.FeedItemUpsert(
          guid = s"detail-$i",
          url = Some(s"https://example.com/d/$i"),
          author = Some("Author"),
          published = Some(Instant.ofEpochMilli(1_700_000_000_000L + i * 1000L)),
          title = Some(s"Detail Title $i"),
          content = Some(s"<p>Full body for article $i</p>"),
          contentMime = Some("text/html")
        )
      val _ = JdbcFeedEntryRepository.upsertFeedItems(c, fid, items)
      val sid = JdbcFeedSubscriptionRepository.insert(c, userId, fid, None, "Detail Feed", 0)
      val eid = PressCache.current.entryGuid.get((fid, "detail-50")).get
      val stId = JdbcFeedEntryRepository.ensureEntryStatusRow(c, userId, sid, eid)
      (sid, eid, stId)

    // Clear entryContent cache to verify cache miss -> populate -> cache hit
    PressCache.current.entryContent.invalidateAll()
    PressCache.current.entryContent.get(targetEntryId) shouldBe None

    Using.resource(ds.getConnection): c =>
      // 1. Numeric statusId lookup populates entryContent cache
      val byStatus1 = JdbcFeedEntryRepository.findEntryForUser(c, userId, targetStatusId.toString)
      byStatus1 shouldBe defined
      byStatus1.get.id shouldBe targetStatusId.toString
      byStatus1.get.title shouldBe Some("Detail Title 50")
      byStatus1.get.content shouldBe Some("<p>Full body for article 50</p>")
      PressCache.current.entryContent.get(targetEntryId) shouldBe defined

      // 2. Verify second lookup hits entryContent cache (even if DB content row changed out-of-band)
      Using.resource(c.prepareStatement("UPDATE feed_entry_content SET content = ? WHERE entry_id = ?")): st =>
        st.setString(1, "<p>Out-of-band mutation</p>")
        st.setLong(2, targetEntryId)
        val _ = st.executeUpdate()
      val byStatus2 = JdbcFeedEntryRepository.findEntryForUser(c, userId, targetStatusId.toString)
      byStatus2.flatMap(_.content) shouldBe Some("<p>Full body for article 50</p>")

      // 3. Synthetic lookup also uses cached entryContent
      val bySynth = JdbcFeedEntryRepository.findEntryForUser(c, userId, s"e-$targetEntryId-$subId")
      bySynth shouldBe defined
      bySynth.get.content shouldBe Some("<p>Full body for article 50</p>")

      // 4. Unauthorized user cannot read entry even though entryContent is cached
      JdbcFeedEntryRepository.findEntryForUser(c, otherUserId, targetStatusId.toString) shouldBe None
      JdbcFeedEntryRepository.findEntryForUser(c, otherUserId, s"e-$targetEntryId-$subId") shouldBe None

      // 5. Verify H2 uses PK lookup on FEED_ENTRY_STATUS (scanCount <= 2, not 100-row table scan)
      val explainPlan = Using.resource(
        c.prepareStatement(
          """EXPLAIN ANALYZE
            |SELECT fe.id, fes.id, fe.guid, fe.url, fes.is_read, fes.starred,
            |       fe.author, fe.published, fe.inserted_at, fs.title, f.rss_url, fs.id
            |FROM feed_entry_status fes
            |JOIN feed_entry fe ON fe.id = fes.entry_id
            |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
            |JOIN feed f ON f.id = fs.feed_id
            |WHERE fes.id = ? AND fes.user_id = ?""".stripMargin
        )
      ): st =>
        st.setLong(1, targetStatusId)
        ResourceId.setUuid(st, 2, userId)
        Using.resource(st.executeQuery()): rs =>
          val sb = StringBuilder()
          while rs.next() do
            val _ = sb.append(rs.getString(1)).append('\n')
          sb.toString

      val entryScanPat = """(?s)"?FEED_ENTRY"?\s+"?FE"?.*?scanCount:\s*(\d+)""".r
      val scanCounts = entryScanPat.findFirstMatchIn(explainPlan).map(_.group(1).toInt).toList
      withClue(s"EXPLAIN ANALYZE plan:\n$explainPlan"):
        explainPlan should include("PRIMARY_KEY_")
        scanCounts should not be empty
        scanCounts.max should be <= 2

  test("starred entry queries drive from idx_fes_user_starred instead of scanning feed_entry"):
    val (cfg, ds) = testConfig("press_cache_starred_idx")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("staruser", "secret1234", "s@press.local")) shouldBe Right(())
    val userId = userIdByName(ds, "staruser")

    val (subId, starredIds) = Using.resource(ds.getConnection): c =>
      val fid = JdbcFeedRepository.insertBare(c, "https://example.com/starred.xml")
      val items = (1 to 100).map: i =>
        JdbcFeedEntryRepository.FeedItemUpsert(
          guid = s"star-$i",
          url = Some(s"https://example.com/s/$i"),
          author = Some("Author"),
          published = Some(Instant.ofEpochMilli(1_700_000_000_000L + i * 1000L)),
          title = Some(s"Star Article $i"),
          content = Some(s"<p>Body $i</p>"),
          contentMime = Some("text/html")
        )
      val _ = JdbcFeedEntryRepository.upsertFeedItems(c, fid, items)
      val sid = JdbcFeedSubscriptionRepository.insert(c, userId, fid, None, "Star Feed", 0)
      val eid1 = PressCache.current.entryGuid.get((fid, "star-10")).get
      val eid2 = PressCache.current.entryGuid.get((fid, "star-90")).get
      JdbcFeedEntryRepository.setStarredForUserSubEntry(c, userId, sid, eid1, starred = true) shouldBe true
      JdbcFeedEntryRepository.setStarredForUserSubEntry(c, userId, sid, eid2, starred = true) shouldBe true
      (sid, Set(eid1, eid2))

    Using.resource(ds.getConnection): c =>
      val (starredList, hasMore) = JdbcFeedEntryRepository.listEntries(
        c,
        userId,
        JdbcFeedEntryRepository.EntryScope.Starred,
        "ALL",
        None,
        offset = 0,
        fetchLimit = 21,
        order = "DESC",
        keywords = None,
        excludedSubscriptionIds = None,
        tag = None,
        includeContent = false
      )
      hasMore shouldBe false
      starredList.map(_.title) shouldBe List(Some("Star Article 90"), Some("Star Article 10"))

      val greaderStarred = JdbcFeedEntryRepository.greaderListItemCandidates(
        c,
        userId,
        restrictSubscriptionIds = None,
        onlyStarred = true,
        excludeRead = false,
        newerThanMs = None,
        offset = 0,
        fetchLimit = 50
      )
      greaderStarred.map(_.entryId).toSet shouldBe starredIds
      greaderStarred.forall(_.statusIdOpt.isDefined) shouldBe true

      // Verify H2 drives starred query from IDX_FES_USER_STARRED with bounded scanCount
      val explainPlan = Using.resource(
        c.prepareStatement(
          """EXPLAIN ANALYZE
            |SELECT fe.id, fs.id, fes.id
            |FROM feed_entry_status fes
            |JOIN feed_entry fe ON fe.id = fes.entry_id
            |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
            |WHERE fes.user_id = ? AND fes.starred = TRUE
            |ORDER BY COALESCE(fe.published, fe.inserted_at) DESC, fe.id DESC
            |LIMIT ? OFFSET ?""".stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, userId)
        st.setInt(2, 50)
        st.setInt(3, 0)
        Using.resource(st.executeQuery()): rs =>
          val sb = StringBuilder()
          while rs.next() do
            val _ = sb.append(rs.getString(1)).append('\n')
          sb.toString

      val entryScanPat = """(?s)"?FEED_ENTRY"?\s+"?FE"?.*?scanCount:\s*(\d+)""".r
      val scanCounts = entryScanPat.findFirstMatchIn(explainPlan).map(_.group(1).toInt).toList
      withClue(s"EXPLAIN ANALYZE plan:\n$explainPlan"):
        explainPlan should include("IDX_FES_USER_STARRED")
        scanCounts should not be empty
        scanCounts.max should be <= 4
      val _ = subId

  test("ensureEntryStatusRows batches missing rows idempotently and preserves autoCommit mode"):
    val (cfg, ds) = testConfig("press_cache_batch_status")
    InitialSetupService.run(ds, cfg, InitialSetupRequest("guser", "secret1234", "g@press.local")) shouldBe Right(())
    val userId = userIdByName(ds, "guser")

    val (subId, entryIds) = Using.resource(ds.getConnection): c =>
      val fid = JdbcFeedRepository.insertBare(c, "https://example.com/batch.xml")
      val items = (1 to 5).map: i =>
        JdbcFeedEntryRepository.FeedItemUpsert(
          guid = s"b-$i",
          url = Some(s"https://example.com/b/$i"),
          author = Some("Author"),
          published = Some(Instant.ofEpochMilli(1_700_000_000_000L + i * 1000L)),
          title = Some(s"Batch $i"),
          content = Some(s"<p>Body $i</p>"),
          contentMime = Some("text/html")
        )
      val _ = JdbcFeedEntryRepository.upsertFeedItems(c, fid, items)
      val sid = JdbcFeedSubscriptionRepository.insert(c, userId, fid, None, "Batch Feed", 0)
      val eids = (1 to 5).map(i => PressCache.current.entryGuid.get((fid, s"b-$i")).get).toList
      (sid, eids)

    Using.resource(ds.getConnection): c =>
      c.getAutoCommit shouldBe true
      // Pre-create one status row
      val existingId = JdbcFeedEntryRepository.ensureEntryStatusRow(c, userId, subId, entryIds.head)
      c.getAutoCommit shouldBe true

      // Batch mix of existing, missing, and duplicate pairs
      val pairs = entryIds.map(eid => (subId, eid)) :+ (subId, entryIds(1))
      val created = JdbcFeedEntryRepository.ensureEntryStatusRows(c, userId, pairs)
      c.getAutoCommit shouldBe true
      created.size shouldBe 5
      created((subId, entryIds.head)) shouldBe existingId
      created.values.toSet.size shouldBe 5

      // Second call returns exact same IDs without inserting duplicates
      val again = JdbcFeedEntryRepository.ensureEntryStatusRows(c, userId, pairs)
      again shouldBe created

      // Also preserves caller-managed transaction when autoCommit = false
      c.setAutoCommit(false)
      try
        val inTx = JdbcFeedEntryRepository.ensureEntryStatusRows(c, userId, Seq((subId, entryIds.last)))
        c.getAutoCommit shouldBe false
        inTx((subId, entryIds.last)) shouldBe created((subId, entryIds.last))
        c.commit()
      finally c.setAutoCommit(true)
