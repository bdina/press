package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import scala.util.Using

final case class SubscribedFeedRow(
  id: UUID,
  rssUrl: String,
  errorCount: Int,
  lastRefresh: Option[Instant]
)

object JdbcFeedRepository:
  def findIdByRssUrl(c: Connection, rssUrl: String): Option[UUID] =
    Using.resource(c.prepareStatement("SELECT id FROM feed WHERE rss_url = ?")): st =>
      st.setString(1, rssUrl)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then Some(ResourceId.getUuid(rs, 1)) else None

  def insertBare(c: Connection, rssUrl: String): UUID =
    val id = ResourceId.newId()
    Using.resource(
      c.prepareStatement(
        "INSERT INTO feed (id, rss_url, error_count) VALUES (?, ?, 0)"
      )
    ): st =>
      ResourceId.setUuid(st, 1, id)
      st.setString(2, rssUrl)
      val _ = st.executeUpdate()
      id

  def updateAfterSuccessfulFetch(
      c: Connection,
      feedId: UUID,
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
      ResourceId.setUuid(st, 4, feedId)
      val _ = st.executeUpdate()
      ()

  def recordFetchSuccessTimestamp(
      c: Connection,
      feedId: UUID,
      refreshedAt: Instant
  ): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed SET last_refresh = ?, message = NULL, error_count = 0
          |WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setTimestamp(1, Timestamp.from(refreshedAt))
      ResourceId.setUuid(st, 2, feedId)
      val _ = st.executeUpdate()
      ()

  def batchUpdateLastRefresh(
      c: Connection,
      updates: Seq[(UUID, Instant)]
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
          ResourceId.setUuid(st, 2, feedId)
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
          val lr = Option(rs.getTimestamp(4)).map(_.toInstant)
          b += SubscribedFeedRow(
            id = ResourceId.getUuid(rs, 1),
            rssUrl = rs.getString(2),
            errorCount = rs.getInt(3),
            lastRefresh = lr
          )
        b.result()

  def recordFetchFailure(c: Connection, feedId: UUID, message: String): Unit =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed SET message = ?, error_count = error_count + 1, last_refresh = CURRENT_TIMESTAMP
          |WHERE id = ?""".stripMargin
      )
    ): st =>
      st.setString(1, message.take(2048))
      ResourceId.setUuid(st, 2, feedId)
      val _ = st.executeUpdate()
      ()
