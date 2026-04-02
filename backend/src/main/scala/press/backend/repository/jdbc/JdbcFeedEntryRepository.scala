package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import press.backend.api.dto.Entry
import scala.util.Using

object JdbcFeedEntryRepository:
  enum EntryScope:
    case All, Starred
    case Category(subscriptionIds: List[Long])

  def subscriptionIdsAll(c: Connection, userId: Long): List[Long] =
    Using.resource(
      c.prepareStatement("SELECT id FROM feed_subscription WHERE user_id = ? ORDER BY id")
    ): st =>
      st.setLong(1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[Long]
        while rs.next() do b += rs.getLong(1)
        b.result()

  def listEntries(
      c: Connection,
      userId: Long,
      scope: EntryScope,
      readType: String,
      newerThan: Option[Long],
      offset: Int,
      fetchLimit: Int,
      order: String,
      keywords: Option[String],
      excludedSubscriptionIds: Option[List[Long]],
      tag: Option[String]
  ): (List[Entry], Boolean) =
    val ignoredRead =
      scope == EntryScope.Starred || keywords.exists(_.trim.nonEmpty) || tag.exists(_.trim.nonEmpty)
    val ord = if order.equalsIgnoreCase("ASC") then "ASC" else "DESC"
    val kw = keywords.map(_.trim).filter(_.nonEmpty)
    val kwPat = kw.map(k => s"%${k.replace("%", "\\%").replace("_", "\\_")}%")
    val excl = excludedSubscriptionIds.filter(_.nonEmpty)
    val sql = StringBuilder()
    sql.append(
      """SELECT fe.id, fes.id, fe.guid, fec.title, fe.url,
        |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.is_read END,
        |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.starred END,
        |fe.author, fe.published, fe.inserted_at, fec.content, fs.title, f.rss_url, fs.id
        |FROM feed_entry fe
        |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id
        |JOIN feed f ON f.id = fs.feed_id
        |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
        |LEFT JOIN feed_entry_status fes
        | ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
        |WHERE fs.user_id = ? """.stripMargin
    )
    scope match
      case EntryScope.All =>
        ()
      case EntryScope.Starred =>
        sql.append(" AND fes.id IS NOT NULL AND fes.starred = TRUE ")
      case EntryScope.Category(ids) =>
        if ids.isEmpty then sql.append(" AND 1=0 ")
        else sql.append(s" AND fs.id IN (${ids.mkString(",")}) ")
    readType match
      case "UNREAD" if !ignoredRead =>
        sql.append(" AND (fes.id IS NULL OR fes.is_read = FALSE) ")
      case _ =>
        ()
    newerThan.foreach: _ =>
      sql.append(" AND COALESCE(fe.published, fe.inserted_at) > ? ")
    kwPat.foreach: _ =>
      sql.append(" AND (fec.title LIKE ? ESCAPE '\\' OR fec.content LIKE ? ESCAPE '\\') ")
    tag.foreach: _ =>
      sql.append(
        """ AND EXISTS (SELECT 1 FROM feed_entry_tag ft
          |WHERE ft.user_id = ? AND ft.entry_id = fe.id AND ft.tag = ?) """.stripMargin
      )
    excl.foreach: xs =>
      sql.append(s" AND fs.id NOT IN (${xs.mkString(",")}) ")
    val safeLimit = fetchLimit.max(0)
    val safeOffset = offset.max(0)
    sql.append(s" ORDER BY COALESCE(fe.published, fe.inserted_at) $ord, fe.id $ord ")
    sql.append(s" LIMIT $safeLimit OFFSET $safeOffset ")
    Using.resource(c.prepareStatement(sql.toString)): st =>
      var i = 1
      st.setLong(i, userId)
      i += 1
      newerThan.foreach: millis =>
        st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(millis)))
        i += 1
      kwPat.foreach: pat =>
        st.setString(i, pat)
        i += 1
        st.setString(i, pat)
        i += 1
      tag.foreach: t =>
        st.setLong(i, userId)
        i += 1
        st.setString(i, t)
        i += 1
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[Entry]
        while rs.next() do
          val entryId = rs.getLong(1)
          val statusId = rs.getLong(2)
          val hasStatus = !rs.wasNull()
          val published = Option(rs.getTimestamp(9)).map(_.toInstant.toEpochMilli)
          val rssUrl = rs.getString(13)
          val subId = rs.getLong(14)
          val idStr =
            if hasStatus then statusId.toString
            else s"e-${entryId}-${subId}"
          b += Entry(
            id = idStr,
            guid = Option(rs.getString(3)).filter(_.nonEmpty),
            title = Option(rs.getString(4)).filter(_.nonEmpty),
            url = Option(rs.getString(5)).filter(_.nonEmpty),
            read = rs.getBoolean(6),
            starred = rs.getBoolean(7),
            published = published,
            updated = None,
            tags = Nil,
            content = Option(rs.getString(11)).filter(_.nonEmpty),
            author = Option(rs.getString(8)).filter(_.nonEmpty),
            feedName = Option(rs.getString(12)).filter(_.nonEmpty),
            feedUrl = Option(rssUrl).filter(_.nonEmpty),
            feedId = Some(subId),
            iconUrl = None
          )
        val rows = b.result()
        val hasMore = rows.length > fetchLimit - 1
        val trimmed = if hasMore then rows.dropRight(1) else rows
        (trimmed, hasMore)

  def markScope(
      c: Connection,
      userId: Long,
      scope: EntryScope,
      read: Boolean,
      olderThan: Option[Long],
      insertedBefore: Option[Long],
      keywords: Option[String],
      excludedSubscriptionIds: Option[List[Long]]
  ): Unit =
    val subIds: List[Long] = scope match
      case EntryScope.All => subscriptionIdsAll(c, userId)
      case EntryScope.Starred => subscriptionIdsAll(c, userId)
      case EntryScope.Category(ids) => ids
    val filtered = excludedSubscriptionIds match
      case Some(xs) if xs.nonEmpty => subIds.filter(id => !xs.contains(id))
      case _ => subIds
    if filtered.isEmpty then return ()
    val inList = filtered.mkString(",")
    val kw = keywords.map(_.trim).filter(_.nonEmpty)
    val kwPat = kw.map(k => s"%${k.replace("%", "\\%").replace("_", "\\_")}%")
    val timeConds = StringBuilder()
    olderThan.foreach: _ =>
      timeConds.append(" AND COALESCE(fe.published, fe.inserted_at) < ? ")
    insertedBefore.foreach: _ =>
      timeConds.append(" AND fe.inserted_at < ? ")
    kwPat.foreach: _ =>
      timeConds.append(" AND (fec.title LIKE ? ESCAPE '\\' OR fec.content LIKE ? ESCAPE '\\') ")

    def runInsert(): Unit =
      val ins = StringBuilder()
      ins.append(
        """INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
          |SELECT fs.user_id, fs.id, fe.id, ?, FALSE
          |FROM feed_subscription fs
          |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
          |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
          |LEFT JOIN feed_entry_status fes
          | ON fes.user_id = fs.user_id AND fes.subscription_id = fs.id AND fes.entry_id = fe.id
          |WHERE fs.user_id = ?
          |AND fs.id IN (""".stripMargin
      )
      ins.append(inList)
      ins.append(") AND fes.id IS NULL ")
      scope match
        case EntryScope.Starred =>
          ins.append(" AND 1=0 ")
        case _ =>
          ()
      ins.append(timeConds.toString)
      Using.resource(c.prepareStatement(ins.toString)): st =>
        var i = 1
        st.setBoolean(i, read)
        i += 1
        st.setLong(i, userId)
        i += 1
        olderThan.foreach: millis =>
          st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(millis)))
          i += 1
        insertedBefore.foreach: millis =>
          st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(millis)))
          i += 1
        kwPat.foreach: pat =>
          st.setString(i, pat)
          i += 1
          st.setString(i, pat)
          i += 1
        (st.executeUpdate(): Unit)

    def runUpdate(): Unit =
      val upd = StringBuilder()
      upd.append(
        """UPDATE feed_entry_status SET is_read = ?
          |WHERE user_id = ?
          |AND subscription_id IN (""".stripMargin
      )
      upd.append(inList)
      upd.append(") ")
      scope match
        case EntryScope.Starred =>
          upd.append(" AND starred = TRUE ")
        case _ =>
          ()
      upd.append(
        """AND entry_id IN (
          |SELECT fe.id FROM feed_entry fe
          |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id
          |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
          |WHERE fs.user_id = ? AND fs.id IN (""".stripMargin
      )
      upd.append(inList)
      upd.append(") ")
      upd.append(timeConds.toString)
      upd.append(")")
      Using.resource(c.prepareStatement(upd.toString)): st =>
        var i = 1
        st.setBoolean(i, read)
        i += 1
        st.setLong(i, userId)
        i += 1
        st.setLong(i, userId)
        i += 1
        olderThan.foreach: millis =>
          st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(millis)))
          i += 1
        insertedBefore.foreach: millis =>
          st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(millis)))
          i += 1
        kwPat.foreach: pat =>
          st.setString(i, pat)
          i += 1
          st.setString(i, pat)
          i += 1
        (st.executeUpdate(): Unit)

    if read then
      runInsert()
      runUpdate()
    else runUpdate()
