package press.backend.db

import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import javax.sql.DataSource
import org.h2.tools.RunScript
import org.slf4j.LoggerFactory
import scala.util.Using

object SchemaMigrationRunner:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))

  def run(ds: DataSource): Unit =
    Using.resource(ds.getConnection): c =>
      c.setAutoCommit(false)
      try
        if !tableExists(c, "PRESS_USER") then
          runScript(c, "/db/migration/V001__init.sql")
          insertVersionRow(c, 1)
        applyV002IfNeeded(c)
        applyV003IfNeeded(c)
        applyV004IfNeeded(c)
        applyV005IfNeeded(c)
        applyV006IfNeeded(c)
        applyV007IfNeeded(c)
        applyV008IfNeeded(c)
        applyV009IfNeeded(c)
        applyV010IfNeeded(c)
        c.commit()
      catch
        case e: Exception =>
          c.rollback()
          log.error("database migration failed", e)
          throw e

  private def applyV002IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 2) then return ()
    if tableExists(c, "FEED_SUBSCRIPTION") && !columnExists(c, "FEED_SUBSCRIPTION", "FILTER") then
      runScript(c, "/db/migration/V002__subscription_filter.sql")
    if !hasVersionRow(c, 2) then insertVersionRow(c, 2)

  private def applyV003IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 3) then return ()
    if tableExists(c, "USER_SETTINGS") && !columnExists(c, "USER_SETTINGS", "PREVIEW_AUTO_READ_DELAY_SECONDS") then
      runScript(c, "/db/migration/V003__user_settings_preview_options.sql")
    if !hasVersionRow(c, 3) then insertVersionRow(c, 3)

  private def applyV004IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 4) then return ()
    if tableExists(c, "PRESS_USER") && !columnExists(c, "PRESS_USER", "PASSWORD_CHANGE_REQUIRED") then
      runScript(c, "/db/migration/V004_press_user_profile_expiry.sql")
    if !hasVersionRow(c, 4) then insertVersionRow(c, 4)

  private def applyV005IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 5) then return ()
    if tableExists(c, "PRESS_USER") && !columnExists(c, "PRESS_USER", "READER_API_PASSWORD_HASH") then
      runScript(c, "/db/migration/V005__reader_api_password.sql")
    if !hasVersionRow(c, 5) then insertVersionRow(c, 5)

  private def applyV006IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 6) then return ()
    if tableExists(c, "USER_SETTINGS") && columnExists(c, "USER_SETTINGS", "PREVIEW_AUTO_READ_DELAY_SECONDS") then
      runScript(c, "/db/migration/V006__preview_auto_read_default.sql")
    if !hasVersionRow(c, 6) then insertVersionRow(c, 6)

  private def applyV007IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 7) then return ()
    if tableExists(c, "PRESS_USER") && !tableExists(c, "GREADER_SESSION") then
      runScript(c, "/db/migration/V007__greader_session.sql")
    if !hasVersionRow(c, 7) then insertVersionRow(c, 7)

  private def applyV008IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 8) then return ()
    if tableExists(c, "USER_SETTINGS") && !columnExists(c, "USER_SETTINGS", "TREE_ROOT_LABEL") then
      runScript(c, "/db/migration/V008__tree_root_label.sql")
    if !hasVersionRow(c, 8) then insertVersionRow(c, 8)

  private def applyV009IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 9) then return ()
    if tableExists(c, "FEED_ENTRY") then
      runScript(c, "/db/migration/V009__entry_listing_indexes.sql")
    if !hasVersionRow(c, 9) then insertVersionRow(c, 9)

  private def applyV010IfNeeded(c: java.sql.Connection): Unit =
    if hasVersionRow(c, 10) then return ()
    if tableExists(c, "PRESS_USER") && !columnHasType(c, "PRESS_USER", "ID", "UUID") then
      runScript(c, "/db/migration/V010__uuid_resource_ids.sql")
    if !hasVersionRow(c, 10) then insertVersionRow(c, 10)

  private def runScript(c: java.sql.Connection, classpath: String): Unit =
    val stream = Option(getClass.getResourceAsStream(classpath))
      .getOrElse(throw new IllegalStateException(s"missing classpath $classpath"))
    Using.resource(stream): s =>
      log.info("applying database migration script={}", classpath)
      Option(RunScript.execute(c, new InputStreamReader(s, StandardCharsets.UTF_8))) match
        case Some(rs) =>
          try ()
          finally rs.close()
        case None => ()

  private def insertVersionRow(c: java.sql.Connection, v: Int): Unit =
    Using.resource(c.prepareStatement("INSERT INTO press_schema_version (version) VALUES (?)")): st =>
      st.setInt(1, v)
      (st.executeUpdate(): Unit)

  private def hasVersionRow(c: java.sql.Connection, v: Int): Boolean =
    Using.resource(
      c.prepareStatement("SELECT 1 FROM press_schema_version WHERE version = ?")
    ): st =>
      st.setInt(1, v)
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  private def tableExists(c: java.sql.Connection, name: String): Boolean =
    Using.resource(
      c.prepareStatement(
        """SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES
          |WHERE UPPER(TABLE_NAME) = ? AND TABLE_SCHEMA = 'PUBLIC'""".stripMargin
      )
    ): st =>
      st.setString(1, name)
      Using.resource(st.executeQuery()): rs =>
        rs.next() && rs.getLong(1) > 0

  private def columnExists(c: java.sql.Connection, table: String, column: String): Boolean =
    Using.resource(
      c.prepareStatement(
        """SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS
          |WHERE UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ? AND TABLE_SCHEMA = 'PUBLIC'""".stripMargin
      )
    ): st =>
      st.setString(1, table)
      st.setString(2, column)
      Using.resource(st.executeQuery()): rs =>
        rs.next() && rs.getLong(1) > 0

  private def columnHasType(
      c: java.sql.Connection,
      table: String,
      column: String,
      expectedType: String
  ): Boolean =
    Using.resource(
      c.prepareStatement(
        """SELECT DATA_TYPE FROM INFORMATION_SCHEMA.COLUMNS
          |WHERE UPPER(TABLE_NAME) = ? AND UPPER(COLUMN_NAME) = ? AND TABLE_SCHEMA = 'PUBLIC'""".stripMargin
      )
    ): st =>
      st.setString(1, table)
      st.setString(2, column)
      Using.resource(st.executeQuery()): rs =>
        rs.next() && Option(rs.getString(1)).exists(_.equalsIgnoreCase(expectedType))
