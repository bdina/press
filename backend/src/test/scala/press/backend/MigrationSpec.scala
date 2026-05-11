package press.backend

import com.typesafe.config.ConfigFactory
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatestplus.junit.JUnitRunner
import press.backend.config.AppConfig
import press.backend.db.DataSourceBuilder
import press.backend.db.SchemaMigrationRunner
import press.backend.repository.jdbc.JdbcUserRepository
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
