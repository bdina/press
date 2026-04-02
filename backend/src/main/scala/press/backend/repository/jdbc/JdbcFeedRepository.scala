package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import scala.util.Using

object JdbcFeedRepository:
  def findIdByRssUrl(c: Connection, rssUrl: String): Option[Long] =
    Using.resource(c.prepareStatement("SELECT id FROM feed WHERE rss_url = ?")): st =>
      st.setString(1, rssUrl)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then Some(rs.getLong(1)) else None

  def insertBare(c: Connection, rssUrl: String): Long =
    Using.resource(
      c.prepareStatement(
        "INSERT INTO feed (rss_url, error_count) VALUES (?, 0)",
        java.sql.Statement.RETURN_GENERATED_KEYS
      )
    ): st =>
      st.setString(1, rssUrl)
      st.executeUpdate()
      Using.resource(st.getGeneratedKeys): k =>
        k.next()
        k.getLong(1)

  def updateAfterSuccessfulFetch(
      c: Connection,
      feedId: Long,
      title: Option[String],
      link: Option[String],
      refreshedAt: Instant
  ): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed SET title = ?, link = ?, last_refresh = ?, message = NULL, error_count = 0
          |WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setString(1, title.orNull)
      st.setString(2, link.orNull)
      st.setTimestamp(3, Timestamp.from(refreshedAt))
      st.setLong(4, feedId)
      st.executeUpdate()
      ()

  def recordFetchFailure(c: Connection, feedId: Long, message: String): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed SET message = ?, error_count = error_count + 1
          |WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setString(1, message.take(2048))
      st.setLong(2, feedId)
      st.executeUpdate()
      ()
