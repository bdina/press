package press.backend

import com.typesafe.config.ConfigFactory
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.repository.jdbc.JdbcFeedCategoryRepository
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.ResourceId
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.UUID
import org.h2.tools.RunScript
import scala.util.Using

@RunWith(classOf[JUnitRunner])
final class MigrationSpec extends AnyFunSuite:
  private def testConfig(jdbcUrl: String) =
    AppConfig(
      ConfigFactory
        .parseString(s"""press {
        http.host = "127.0.0.1"
        http.port = 0
        jdbc.url = "$jdbcUrl"
        jdbc.user = sa
        jdbc.password = ""
        allow-registrations = false
        image-proxy-enabled = false
        demo-account-enabled = false
        app-version = "test"
        }""")
        .resolve()
    )

  test("V001 creates schema and version row"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_a;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      assert(JdbcUserRepository.countUsers(c) == 0L)
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 1")
        assert(rs.next())
        assert(rs.getInt(1) == 1)
      finally st.close()

  test("second run is idempotent for existing schema"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_b;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      assert(JdbcUserRepository.countUsers(c) == 0L)

  test("V002 records version and adds feed_subscription.filter"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_c;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 2")
        assert(rs.next())
        assert(rs.getInt(1) == 2)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'FEED_SUBSCRIPTION'
            |AND UPPER(COLUMN_NAME) = 'FILTER'""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getLong(1) == 1L)
      finally st2.close()

  test("V003 adds preview settings columns with expected defaults"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_d;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 3")
        assert(rs.next())
        assert(rs.getInt(1) == 3)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'USER_SETTINGS'
            |AND UPPER(COLUMN_NAME) IN
            |('PREVIEW_AUTO_READ_DELAY_SECONDS', 'PREVIEW_MAX_CHARS', 'PREVIEW_INCLUDE_IMAGES')""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getLong(1) == 3L)
      finally st2.close()

  test("V003 is idempotent when schema already migrated"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_e;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT COUNT(*) FROM press_schema_version WHERE version = 3")
        assert(rs.next())
        assert(rs.getInt(1) == 1)
      finally st.close()

  test("V004 adds press_user full_name and password_change_required"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_f;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 4")
        assert(rs.next())
        assert(rs.getInt(1) == 4)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'PRESS_USER'
            |AND UPPER(COLUMN_NAME) IN ('FULL_NAME', 'PASSWORD_CHANGE_REQUIRED')""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getLong(1) == 2L)
      finally st2.close()

  test("V005 adds reader API password columns"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_g;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 5")
        assert(rs.next())
        assert(rs.getInt(1) == 5)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'PRESS_USER'
            |AND UPPER(COLUMN_NAME) IN ('READER_API_PASSWORD_HASH', 'READER_API_SALT')""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getLong(1) == 2L)
      finally st2.close()

  test("V006 sets preview auto-read column default to 2 seconds"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_h;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 6")
        assert(rs.next())
        assert(rs.getInt(1) == 6)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COLUMN_DEFAULT FROM INFORMATION_SCHEMA.COLUMNS
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'USER_SETTINGS'
            |AND UPPER(COLUMN_NAME) = 'PREVIEW_AUTO_READ_DELAY_SECONDS'""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getString(1) == "2")
      finally st2.close()

  test("V007 adds greader_session table"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_i;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 7")
        assert(rs.next())
        assert(rs.getInt(1) == 7)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'GREADER_SESSION'""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getLong(1) == 1L)
      finally st2.close()

  test("V008 adds user_settings.tree_root_label"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_v8;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 8")
        assert(rs.next())
        assert(rs.getInt(1) == 8)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'USER_SETTINGS'
            |AND UPPER(COLUMN_NAME) = 'TREE_ROOT_LABEL'""".stripMargin
        )
        assert(rs2.next())
        assert(rs2.getLong(1) == 1L)
      finally st2.close()

  test("V009 adds feed_entry and feed_entry_status listing indexes"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_v9;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      val st = c.createStatement()
      try
        val rs = st.executeQuery("SELECT version FROM press_schema_version WHERE version = 9")
        assert(rs.next())
        assert(rs.getInt(1) == 9)
      finally st.close()
      val st2 = c.createStatement()
      try
        val rs2 = st2.executeQuery(
          """SELECT INDEX_NAME FROM INFORMATION_SCHEMA.INDEXES
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'FEED_ENTRY'
            |AND UPPER(INDEX_NAME) = 'IDX_FEED_ENTRY_FEED_INSERTED_AT'""".stripMargin
        )
        assert(rs2.next())
      finally st2.close()
      val st3 = c.createStatement()
      try
        val rs3 = st3.executeQuery(
          """SELECT COUNT(*) FROM INFORMATION_SCHEMA.INDEXES
            |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = 'FEED_ENTRY_STATUS'
            |AND UPPER(INDEX_NAME) IN ('IDX_FES_USER_ENTRY', 'IDX_FES_USER_STARRED')""".stripMargin
        )
        assert(rs3.next())
        assert(rs3.getLong(1) == 2L)
      finally st3.close()

  test("V010 migrates resource keys to native UUID and retains BIGINT for entries and statuses"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_v10_fresh;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    SchemaMigrationRunner.run(ds)
    SchemaMigrationRunner.run(ds)
    Using.resource(ds.getConnection): c =>
      Using.resource(c.createStatement()): st =>
        Using.resource(st.executeQuery("SELECT COUNT(*) FROM press_schema_version WHERE version = 10")): rs =>
          assert(rs.next())
          assert(rs.getInt(1) == 1)

      def colType(table: String, col: String): String =
        Using.resource(
          c.prepareStatement(
            """SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS
              |WHERE TABLE_SCHEMA = 'PUBLIC' AND UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ?""".stripMargin
          )
        ): st =>
          st.setString(1, table.toUpperCase)
          st.setString(2, col.toUpperCase)
          Using.resource(st.executeQuery()): rs =>
            assert(rs.next(), s"missing column $table.$col")
            rs.getString(1).toUpperCase

      assert(colType("press_user", "id") == "UUID")
      assert(colType("user_role", "user_id") == "UUID")
      assert(colType("user_settings", "user_id") == "UUID")
      assert(colType("greader_session", "user_id") == "UUID")
      assert(colType("feed_category", "id") == "UUID")
      assert(colType("feed_category", "user_id") == "UUID")
      assert(colType("feed_category", "parent_id") == "UUID")
      assert(colType("feed", "id") == "UUID")
      assert(colType("feed_subscription", "id") == "UUID")
      assert(colType("feed_subscription", "user_id") == "UUID")
      assert(colType("feed_subscription", "feed_id") == "UUID")
      assert(colType("feed_subscription", "category_id") == "UUID")
      assert(colType("feed_entry", "feed_id") == "UUID")
      assert(colType("feed_entry_status", "user_id") == "UUID")
      assert(colType("feed_entry_status", "subscription_id") == "UUID")
      assert(colType("feed_entry_tag", "user_id") == "UUID")
      assert(colType("feed_entry", "id") == "BIGINT")
      assert(colType("feed_entry_content", "entry_id") == "BIGINT")
      assert(colType("feed_entry_status", "id") == "BIGINT")

  test("V010 upgrades a populated V009 database preserving config, nested folders, posts, statuses, and tags"):
    val cfg = testConfig("jdbc:h2:mem:press_migration_v10_upgrade;DB_CLOSE_DELAY=-1")
    val ds = DataSourceBuilder.build(cfg)
    val preScripts = List(
      (1, "/db/migration/V001__init.sql"),
      (2, "/db/migration/V002__subscription_filter.sql"),
      (3, "/db/migration/V003__user_settings_preview_options.sql"),
      (4, "/db/migration/V004_press_user_profile_expiry.sql"),
      (5, "/db/migration/V005__reader_api_password.sql"),
      (6, "/db/migration/V006__preview_auto_read_default.sql"),
      (7, "/db/migration/V007__greader_session.sql"),
      (8, "/db/migration/V008__tree_root_label.sql"),
      (9, "/db/migration/V009__entry_listing_indexes.sql")
    )
    var aliceStatus1Id = 0L
    var aliceStatus2Id = 0L
    var bobStatus1Id = 0L
    var entry1Id = 0L
    var entry2Id = 0L
    Using.resource(ds.getConnection): c =>
      preScripts.foreach: (v, path) =>
        val in = Option(getClass.getResourceAsStream(path)).getOrElse(fail(s"missing $path"))
        Using.resource(InputStreamReader(in, StandardCharsets.UTF_8))(r => RunScript.execute(c, r))
        if v > 1 then
          Using.resource(c.prepareStatement("INSERT INTO press_schema_version (version) VALUES (?)")): st =>
            st.setInt(1, v)
            val _ = st.executeUpdate()

      def insertReturningId(sql: String): Long =
        Using.resource(c.prepareStatement(sql, java.sql.Statement.RETURN_GENERATED_KEYS)): st =>
          val _ = st.executeUpdate()
          Using.resource(st.getGeneratedKeys): rs =>
            assert(rs.next())
            rs.getLong(1)

      def exec(sql: String): Unit =
        Using.resource(c.createStatement()): st =>
          val _ = st.executeUpdate(sql)

      val aliceId = insertReturningId(
        "INSERT INTO press_user (name, email, password_hash, salt, api_key) VALUES ('alice', 'a@example.com', X'01', X'02', 'alice-key')"
      )
      val bobId = insertReturningId(
        "INSERT INTO press_user (name, email, password_hash, salt, api_key) VALUES ('bob', 'b@example.com', X'03', X'04', 'bob-key')"
      )
      exec(s"INSERT INTO user_role (user_id, role) VALUES ($aliceId, 'ADMIN'), ($aliceId, 'USER'), ($bobId, 'USER')")
      exec(
        s"INSERT INTO user_settings (user_id, reading_mode, reading_order, tree_root_label) VALUES ($aliceId, 'UNREAD', 'DESC', 'AliceRoot'), ($bobId, 'ALL', 'ASC', 'BobRoot')"
      )
      exec(
        s"INSERT INTO greader_session (auth_key, user_id, created_at, action_token) VALUES ('alice|tok1', $aliceId, 1700000000000, 'act1'), ('bob|tok2', $bobId, 1700000000000, 'act2')"
      )
      val newsCatId = insertReturningId(
        s"INSERT INTO feed_category (user_id, parent_id, name, position) VALUES ($aliceId, NULL, 'News', 0)"
      )
      val techCatId = insertReturningId(
        s"INSERT INTO feed_category (user_id, parent_id, name, position) VALUES ($aliceId, $newsCatId, 'Tech', 1)"
      )
      val bobCatId = insertReturningId(
        s"INSERT INTO feed_category (user_id, parent_id, name, position) VALUES ($bobId, NULL, 'BobCat', 0)"
      )
      val feed1Id = insertReturningId(
        "INSERT INTO feed (rss_url, link, title) VALUES ('https://example.com/a.xml', 'https://example.com/a', 'Feed A')"
      )
      val feed2Id = insertReturningId(
        "INSERT INTO feed (rss_url, link, title) VALUES ('https://example.com/b.xml', 'https://example.com/b', 'Feed B')"
      )
      val aliceSub1 = insertReturningId(
        s"INSERT INTO feed_subscription (user_id, feed_id, category_id, title, position, filter) VALUES ($aliceId, $feed1Id, $techCatId, 'Alice A', 0, 'scala')"
      )
      val aliceSub2 = insertReturningId(
        s"INSERT INTO feed_subscription (user_id, feed_id, category_id, title, position) VALUES ($aliceId, $feed2Id, NULL, 'Alice B', 1)"
      )
      val bobSub1 = insertReturningId(
        s"INSERT INTO feed_subscription (user_id, feed_id, category_id, title, position) VALUES ($bobId, $feed1Id, $bobCatId, 'Bob A', 0)"
      )
      entry1Id = insertReturningId(
        s"INSERT INTO feed_entry (feed_id, guid, url) VALUES ($feed1Id, 'guid-1', 'https://example.com/a/1')"
      )
      entry2Id = insertReturningId(
        s"INSERT INTO feed_entry (feed_id, guid, url) VALUES ($feed2Id, 'guid-2', 'https://example.com/b/2')"
      )
      exec(
        s"INSERT INTO feed_entry_content (entry_id, title, content, content_mime) VALUES ($entry1Id, 'Entry 1', '<p>one</p>', 'text/html'), ($entry2Id, 'Entry 2', '<p>two</p>', 'text/html')"
      )
      aliceStatus1Id = insertReturningId(
        s"INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred) VALUES ($aliceId, $aliceSub1, $entry1Id, TRUE, TRUE)"
      )
      aliceStatus2Id = insertReturningId(
        s"INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred) VALUES ($aliceId, $aliceSub2, $entry2Id, FALSE, FALSE)"
      )
      bobStatus1Id = insertReturningId(
        s"INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred) VALUES ($bobId, $bobSub1, $entry1Id, FALSE, TRUE)"
      )
      exec(s"INSERT INTO feed_entry_tag (user_id, entry_id, tag) VALUES ($aliceId, $entry1Id, 'saved')")

    SchemaMigrationRunner.run(ds)
    SchemaMigrationRunner.run(ds)

    Using.resource(ds.getConnection): c =>
      val alice = JdbcUserRepository.findByName(c, "alice").getOrElse(fail("alice missing"))
      val bob = JdbcUserRepository.findByName(c, "bob").getOrElse(fail("bob missing"))
      assert(alice.id.version() == 7 && alice.id.variant() == 2)
      assert(bob.id.version() == 7 && bob.id.variant() == 2)
      assert(alice.id != bob.id)
      assert(JdbcUserRepository.isAdmin(c, alice.id))
      assert(!JdbcUserRepository.isAdmin(c, bob.id))

      val aliceCats = JdbcFeedCategoryRepository.listByUser(c, alice.id)
      assert(aliceCats.size == 2)
      val news = aliceCats.find(_.name == "News").getOrElse(fail("News missing"))
      val tech = aliceCats.find(_.name == "Tech").getOrElse(fail("Tech missing"))
      assert(news.parentId.isEmpty)
      assert(tech.parentId.contains(news.id))
      assert(news.id.version() == 7 && tech.id.version() == 7)

      val aliceSubs = JdbcFeedSubscriptionRepository.listByUser(c, alice.id)
      val bobSubs = JdbcFeedSubscriptionRepository.listByUser(c, bob.id)
      assert(aliceSubs.size == 2)
      assert(bobSubs.size == 1)
      val aSub1 = aliceSubs.find(_.title == "Alice A").getOrElse(fail("Alice A missing"))
      val aSub2 = aliceSubs.find(_.title == "Alice B").getOrElse(fail("Alice B missing"))
      val bSub1 = bobSubs.head
      assert(aSub1.categoryId.contains(tech.id))
      assert(aSub1.filter.contains("scala"))
      assert(aSub2.categoryId.isEmpty)
      assert(aSub1.feedId == bSub1.feedId)
      assert(aSub1.id.version() == 7 && aSub1.feedId.version() == 7)

      Using.resource(
        c.prepareStatement(
          "SELECT user_id, subscription_id, entry_id, is_read, starred FROM feed_entry_status WHERE id = ?"
        )
      ): st =>
        st.setLong(1, aliceStatus1Id)
        Using.resource(st.executeQuery()): rs =>
          assert(rs.next())
          assert(ResourceId.getUuid(rs, 1) == alice.id)
          assert(ResourceId.getUuid(rs, 2) == aSub1.id)
          assert(rs.getLong(3) == entry1Id)
          assert(rs.getBoolean(4))
          assert(rs.getBoolean(5))

        st.setLong(1, aliceStatus2Id)
        Using.resource(st.executeQuery()): rs =>
          assert(rs.next())
          assert(ResourceId.getUuid(rs, 1) == alice.id)
          assert(ResourceId.getUuid(rs, 2) == aSub2.id)
          assert(rs.getLong(3) == entry2Id)
          assert(!rs.getBoolean(4))

        st.setLong(1, bobStatus1Id)
        Using.resource(st.executeQuery()): rs =>
          assert(rs.next())
          assert(ResourceId.getUuid(rs, 1) == bob.id)
          assert(ResourceId.getUuid(rs, 2) == bSub1.id)
          assert(rs.getLong(3) == entry1Id)
          assert(rs.getBoolean(5))

      Using.resource(
        c.prepareStatement("SELECT tag FROM feed_entry_tag WHERE user_id = ? AND entry_id = ?")
      ): st =>
        ResourceId.setUuid(st, 1, alice.id)
        st.setLong(2, entry1Id)
        Using.resource(st.executeQuery()): rs =>
          assert(rs.next())
          assert(rs.getString(1) == "saved")

      Using.resource(
        c.prepareStatement("SELECT user_id FROM greader_session WHERE auth_key = 'alice|tok1'")
      ): st =>
        Using.resource(st.executeQuery()): rs =>
          assert(rs.next())
          assert(ResourceId.getUuid(rs, 1) == alice.id)

      val newUserId: UUID = JdbcUserRepository.insertUser(c, "carol", None, Array(1.toByte), Array(2.toByte))
      assert(newUserId.version() == 7 && newUserId.variant() == 2)
