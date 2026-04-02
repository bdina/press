package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.ZoneOffset
import scala.util.Using

object JdbcFeedSubscriptionRepository:
  final case class SubscriptionRow(
    id: Long,
    userId: Long,
    feedId: Long,
    categoryId: Option[Long],
    title: String,
    position: Int,
    lastForceRefresh: Option[Timestamp],
    rssUrl: String,
    feedMessage: Option[String],
    errorCount: Int,
    lastRefresh: Option[Timestamp]
  )

  def listByUser(c: Connection, userId: Long): List[SubscriptionRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT fs.id, fs.user_id, fs.feed_id, fs.category_id, fs.title, fs.position,
          |fs.last_force_refresh, f.rss_url, f.message, f.error_count, f.last_refresh
          |FROM feed_subscription fs
          |JOIN feed f ON f.id = fs.feed_id
          |WHERE fs.user_id = ?
          |ORDER BY fs.category_id NULLS FIRST, fs.position, fs.id""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[SubscriptionRow]
        while rs.next() do
          val catRaw = rs.getLong(4)
          val categoryId = if rs.wasNull() then None else Some(catRaw)
          b += SubscriptionRow(
            id = rs.getLong(1),
            userId = rs.getLong(2),
            feedId = rs.getLong(3),
            categoryId = categoryId,
            title = rs.getString(5),
            position = rs.getInt(6),
            lastForceRefresh = Option(rs.getTimestamp(7)),
            rssUrl = rs.getString(8),
            feedMessage = Option(rs.getString(9)).filter(_.nonEmpty),
            errorCount = rs.getInt(10),
            lastRefresh = Option(rs.getTimestamp(11)).filter(_ => !rs.wasNull())
          )
        b.result()

  def unreadCountBySubscription(c: Connection, userId: Long): Map[Long, Int] =
    Using.resource(
      c.prepareStatement(
        """SELECT fs.id,
          |CAST(COUNT(fe.id) AS INT) AS unread
          |FROM feed_subscription fs
          |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
          |LEFT JOIN feed_entry_status fes
          |  ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
          |WHERE fs.user_id = ?
          |AND (fes.id IS NULL OR fes.is_read = FALSE)
          |GROUP BY fs.id""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = Map.newBuilder[Long, Int]
        while rs.next() do b += rs.getLong(1) -> rs.getInt(2)
        b.result()

  def tsIso(ts: Timestamp): String =
    ts.toInstant.atOffset(ZoneOffset.UTC).toString
