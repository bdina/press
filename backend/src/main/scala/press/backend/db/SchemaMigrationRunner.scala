package press.backend.db

import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import javax.sql.DataSource
import org.h2.tools.RunScript
import scala.util.Using

object SchemaMigrationRunner:
  def run(ds: DataSource): Unit =
    Using.resource(ds.getConnection): c =>
      c.setAutoCommit(false)
      try
        if !tableExists(c, "PRESS_USER") then
          val stream = Option(getClass.getResourceAsStream("/db/migration/V001__init.sql"))
            .getOrElse(throw new IllegalStateException("missing classpath /db/migration/V001__init.sql"))
          Using.resource(stream): s =>
            Option(RunScript.execute(c, new InputStreamReader(s, StandardCharsets.UTF_8))) match
              case Some(rs) =>
                try ()
                finally rs.close()
              case None => ()
          Using.resource(c.prepareStatement("INSERT INTO press_schema_version (version) VALUES (?)")): st =>
            st.setInt(1, 1)
            (st.executeUpdate(): Unit)
        c.commit()
      catch
        case e: Exception =>
          c.rollback()
          throw e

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
