package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.ZoneOffset
import scala.util.Using

object JdbcFeedSubscriptionRepository:
  private val subscriptionTextFilterPredicate =
    """( TRIM(COALESCE(fs.filter, '')) = ''
      | OR COALESCE(fec.title, '') LIKE ('%' || fs.filter || '%')
      | OR COALESCE(fec.content, '') LIKE ('%' || fs.filter || '%')
      |) """.stripMargin.replace('\n', ' ')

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
    lastRefresh: Option[Timestamp],
    filter: Option[String]
  )

  def findByIdForUser(c: Connection, userId: Long, subscriptionId: Long): Option[SubscriptionRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT fs.id, fs.user_id, fs.feed_id, fs.category_id, fs.title, fs.position,
          |fs.last_force_refresh, f.rss_url, f.message, f.error_count, f.last_refresh, fs.filter
          |FROM feed_subscription fs
          |JOIN feed f ON f.id = fs.feed_id
          |WHERE fs.user_id = ? AND fs.id = ?""".stripMargin
      )
    ): st =>
      st.setLong(1, userId)
      st.setLong(2, subscriptionId)
      Using.resource(st.executeQuery()): rs =>
        if !rs.next() then None
        else
          val catRaw = rs.getLong(4)
          val categoryId = if rs.wasNull() then None else Some(catRaw)
          Some(
            SubscriptionRow(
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
              lastRefresh = Option(rs.getTimestamp(11)).filter(_ => !rs.wasNull()),
              filter = Option(rs.getString(12)).filter(_.nonEmpty)
            )
          )

  def userHasFeed(c: Connection, userId: Long, feedId: Long): Boolean =
    Using.resource(
      c.prepareStatement("SELECT 1 FROM feed_subscription WHERE user_id = ? AND feed_id = ?")
    ): st =>
      st.setLong(1, userId)
      st.setLong(2, feedId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  def nextPosition(c: Connection, userId: Long, categoryId: Option[Long]): Int =
    val sql = categoryId match
      case None =>
        """SELECT COALESCE(MAX(position), -1) + 1 FROM feed_subscription
          |WHERE user_id = ? AND category_id IS NULL""".stripMargin
      case Some(_) =>
        """SELECT COALESCE(MAX(position), -1) + 1 FROM feed_subscription
          |WHERE user_id = ? AND category_id = ?""".stripMargin
    Using.resource(c.prepareStatement(sql)): st =>
      st.setLong(1, userId)
      categoryId.foreach(st.setLong(2, _))
      Using.resource(st.executeQuery()): rs =>
        rs.next()
        rs.getInt(1)

  def insert(
      c: Connection,
      userId: Long,
      feedId: Long,
      categoryId: Option[Long],
      title: String,
      position: Int
  ): Long =
    Using.resource(
      c.prepareStatement(
        """INSERT INTO feed_subscription (user_id, feed_id, category_id, title, position)
          |VALUES (?, ?, ?, ?, ?)""".stripMargin,
        java.sql.Statement.RETURN_GENERATED_KEYS
      )
    ): st =>
      st.setLong(1, userId)
      st.setLong(2, feedId)
      categoryId match
        case None => st.setNull(3, java.sql.Types.BIGINT)
        case Some(cid) => st.setLong(3, cid)
      st.setString(4, title)
      st.setInt(5, position)
      st.executeUpdate()
      Using.resource(st.getGeneratedKeys): k =>
        k.next()
        k.getLong(1)

  def updateFeedId(c: Connection, userId: Long, subscriptionId: Long, newFeedId: Long): Boolean =
    Using.resource(
      c.prepareStatement(
        "UPDATE feed_subscription SET feed_id = ? WHERE user_id = ? AND id = ?"
      )
    ): st =>
      st.setLong(1, newFeedId)
      st.setLong(2, userId)
      st.setLong(3, subscriptionId)
      st.executeUpdate() > 0

  def delete(c: Connection, userId: Long, subscriptionId: Long): Boolean =
    Using.resource(
      c.prepareStatement("DELETE FROM feed_subscription WHERE user_id = ? AND id = ?")
    ): st =>
      st.setLong(1, userId)
      st.setLong(2, subscriptionId)
      st.executeUpdate() > 0

  def updateModify(
      c: Connection,
      userId: Long,
      subscriptionId: Long,
      title: Option[String],
      categoryId: Option[Option[Long]],
      position: Option[Int],
      filter: Option[Option[String]]
  ): Boolean =
    val sets = List.newBuilder[String]
    title.foreach: _ =>
      sets += "title = ?"
    categoryId match
      case None => ()
      case Some(None) => sets += "category_id = NULL"
      case Some(Some(_)) => sets += "category_id = ?"
    position.foreach: _ =>
      sets += "position = ?"
    filter match
      case None => ()
      case Some(None) => sets += "filter = NULL"
      case Some(Some(_)) => sets += "filter = ?"
    val parts = sets.result()
    if parts.isEmpty then return true
    val sql =
      s"UPDATE feed_subscription SET ${parts.mkString(", ")} WHERE user_id = ? AND id = ?"
    Using.resource(c.prepareStatement(sql)): st =>
      var i = 1
      title.foreach: t =>
        st.setString(i, t)
        i += 1
      categoryId match
        case Some(Some(cid)) =>
          st.setLong(i, cid)
          i += 1
        case _ => ()
      position.foreach: p =>
        st.setInt(i, p)
        i += 1
      filter match
        case Some(Some(fv)) =>
          st.setString(i, fv)
          i += 1
        case _ => ()
      st.setLong(i, userId)
      i += 1
      st.setLong(i, subscriptionId)
      st.executeUpdate() > 0

  def listByUser(c: Connection, userId: Long): List[SubscriptionRow] =
    Using.resource(
      c.prepareStatement(
        """SELECT fs.id, fs.user_id, fs.feed_id, fs.category_id, fs.title, fs.position,
          |fs.last_force_refresh, f.rss_url, f.message, f.error_count, f.last_refresh, fs.filter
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
            lastRefresh = Option(rs.getTimestamp(11)).filter(_ => !rs.wasNull()),
            filter = Option(rs.getString(12)).filter(_.nonEmpty)
          )
        b.result()

  def hasAnyFilter(
      c: Connection,
      userId: Long,
      subscriptionIds: Option[List[Long]] = None
  ): Boolean =
    subscriptionIds match
      case Some(Nil) => false
      case Some(ids) =>
        val placeholders = List.fill(ids.size)("?").mkString(",")
        Using.resource(
          c.prepareStatement(
            s"""SELECT 1 FROM feed_subscription
              |WHERE user_id = ? AND id IN ($placeholders) AND TRIM(COALESCE(filter, '')) <> ''
              |LIMIT 1""".stripMargin
          )
        ): st =>
          st.setLong(1, userId)
          var i = 2
          ids.foreach: id =>
            st.setLong(i, id)
            i += 1
          Using.resource(st.executeQuery()): rs =>
            rs.next()
      case None =>
        Using.resource(
          c.prepareStatement(
            """SELECT 1 FROM feed_subscription
              |WHERE user_id = ? AND TRIM(COALESCE(filter, '')) <> ''
              |LIMIT 1""".stripMargin
          )
        ): st =>
          st.setLong(1, userId)
          Using.resource(st.executeQuery()): rs =>
            rs.next()

  def listUserIdsByFeed(c: Connection, feedId: Long): List[Long] =
    Using.resource(
      c.prepareStatement("SELECT DISTINCT user_id FROM feed_subscription WHERE feed_id = ?")
    ): st =>
      st.setLong(1, feedId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[Long]
        while rs.next() do b += rs.getLong(1)
        b.result()

  def listUserSubscriptionsByFeed(c: Connection, feedId: Long): List[(Long, Long)] =
    Using.resource(
      c.prepareStatement("SELECT user_id, id FROM feed_subscription WHERE feed_id = ?")
    ): st =>
      st.setLong(1, feedId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[(Long, Long)]
        while rs.next() do b += (rs.getLong(1) -> rs.getLong(2))
        b.result()

  def unreadStatsBySubscription(c: Connection, userId: Long): Map[Long, (Int, Option[Long])] =
    unreadStatsBySubscriptions(c, userId, None)

  def unreadStatsBySubscriptions(
      c: Connection,
      userId: Long,
      subscriptionIds: Option[List[Long]] = None
  ): Map[Long, (Int, Option[Long])] =
    val distinctIds = subscriptionIds.map(_.distinct)
    if distinctIds.contains(Nil) then return Map.empty

    val subInClause = distinctIds match
      case Some(ids) => s" AND fs.id IN (${List.fill(ids.size)("?").mkString(",")})"
      case None => ""

    def runStatsQuery(sql: String): Map[Long, (Int, Option[Long])] =
      Using.resource(c.prepareStatement(sql)): st =>
        st.setLong(1, userId)
        var i = 2
        distinctIds.foreach: ids =>
          ids.foreach: sid =>
            st.setLong(i, sid)
            i += 1
        Using.resource(st.executeQuery()): rs =>
          val b = Map.newBuilder[Long, (Int, Option[Long])]
          while rs.next() do
            val newestTs = rs.getTimestamp(3)
            val newestMs =
              if rs.wasNull() then None
              else Some(newestTs.toInstant.toEpochMilli)
            b += rs.getLong(1) -> (rs.getInt(2), newestMs)
          b.result()

    val unfilteredSql =
      s"""SELECT fs.id,
        |CAST(COUNT(*) AS INT) AS unread,
        |MAX(COALESCE(fe.published, fe.inserted_at)) AS newest
        |FROM feed_subscription fs
        |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
        |LEFT JOIN feed_entry_status fes
        |  ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
        |WHERE fs.user_id = ?$subInClause
        |  AND TRIM(COALESCE(fs.filter, '')) = ''
        |  AND (fes.id IS NULL OR fes.is_read = FALSE)
        |GROUP BY fs.id""".stripMargin

    val unfiltered = runStatsQuery(unfilteredSql)
    if !hasAnyFilter(c, userId, distinctIds) then unfiltered
    else
      val filteredSql =
        s"""SELECT fs.id,
          |CAST(COUNT(*) AS INT) AS unread,
          |MAX(COALESCE(fe.published, fe.inserted_at)) AS newest
          |FROM feed_subscription fs
          |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
          |LEFT JOIN feed_entry_status fes
          |  ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
          |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
          |WHERE fs.user_id = ?$subInClause
          |  AND TRIM(COALESCE(fs.filter, '')) <> ''
          |  AND (fes.id IS NULL OR fes.is_read = FALSE)
          |  AND $subscriptionTextFilterPredicate
          |GROUP BY fs.id""".stripMargin
      unfiltered ++ runStatsQuery(filteredSql)

  def unreadCountBySubscription(c: Connection, userId: Long): Map[Long, Int] =
    unreadStatsBySubscription(c, userId).map { case (k, v) => k -> v._1 }

  def tsIso(ts: Timestamp): String =
    ts.toInstant.atOffset(ZoneOffset.UTC).toString
