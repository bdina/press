package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import scala.util.Using

final case class SubscribedFeedRow(
  id: Long,
  rssUrl: String,
  errorCount: Int,
  lastRefresh: Option[Instant]
)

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

  def recordFetchSuccessTimestamp(
      c: Connection,
      feedId: Long,
      refreshedAt: Instant
  ): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed SET last_refresh = ?, message = NULL, error_count = 0
          |WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setTimestamp(1, Timestamp.from(refreshedAt))
      st.setLong(2, feedId)
      val _ = st.executeUpdate()
      ()

  def batchUpdateLastRefresh(
      c: Connection,
      updates: Seq[(Long, Instant)]
  ): Int =
    if updates.isEmpty then 0
    else
      Using.resource(
        c.prepareStatement(
          """UPDATE feed SET last_refresh = ?
            |WHERE id = ? AND error_count = 0""".stripMargin
        )
      ): st =>
        var updated = 0
        updates.foreach: (feedId, refreshedAt) =>
          st.setTimestamp(1, Timestamp.from(refreshedAt))
          st.setLong(2, feedId)
          updated += st.executeUpdate()
        updated

  def listSubscribedFeeds(c: Connection): Seq[SubscribedFeedRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT f.id, f.rss_url, f.error_count, f.last_refresh
          |FROM feed f
          |WHERE EXISTS (SELECT 1 FROM feed_subscription fs WHERE fs.feed_id = f.id)""".stripMargin
      )
    ): st =>
      Using.resource(st.executeQuery()): rs =>
        val b = Seq.newBuilder[SubscribedFeedRow]
        while rs.next() do
          val lr =
            Option(rs.getTimestamp(4)).map(ts => ts.toInstant)
          b += SubscribedFeedRow(
            id = rs.getLong(1),
            rssUrl = rs.getString(2),
            errorCount = rs.getInt(3),
            lastRefresh = lr
          )
        b.result()

  def recordFetchFailure(c: Connection, feedId: Long, message: String): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed SET message = ?, error_count = error_count + 1, last_refresh = CURRENT_TIMESTAMP
          |WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setString(1, message.take(2048))
      st.setLong(2, feedId)
      st.executeUpdate()
      ()
