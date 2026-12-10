package press.backend.repository.jdbc

import java.sql.Connection
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID
import press.backend.api.dto.Entry
import scala.util.Using

object JdbcFeedEntryRepository:
  def deleteStatusesForSubscription(c: Connection, subscriptionId: UUID): Unit =
    Using.resource(
      c.prepareStatement("DELETE FROM feed_entry_status WHERE subscription_id = ?")
    ): st =>
      ResourceId.setUuid(st, 1, subscriptionId)
      val _ = st.executeUpdate()
      ()

  final case class FeedItemUpsert(
      guid: String,
      url: Option[String],
      author: Option[String],
      published: Option[Instant],
      title: Option[String],
      content: Option[String],
      contentMime: Option[String]
  )

  final case class UpsertSummary(
      inserted: Int,
      updated: Int,
      unchanged: Int
  ):
    def changed: Int = inserted + updated
    def total: Int = inserted + updated + unchanged

  private enum UpsertAction:
    case Inserted, Updated, Unchanged

  def upsertFeedItems(c: Connection, feedId: UUID, items: Seq[FeedItemUpsert]): UpsertSummary =
    var inserted = 0
    var updated = 0
    var unchanged = 0
    items.foreach: it =>
      upsertOneFeedItem(c, feedId, it) match
        case UpsertAction.Inserted => inserted += 1
        case UpsertAction.Updated => updated += 1
        case UpsertAction.Unchanged => unchanged += 1
    UpsertSummary(inserted = inserted, updated = updated, unchanged = unchanged)

  private def upsertOneFeedItem(c: Connection, feedId: UUID, it: FeedItemUpsert): UpsertAction =
    val cache = press.backend.cache.PressCache.current
    val existingId =
      cache.entryGuid.get((feedId, it.guid)).orElse:
        val fromDb = Using.resource(
          c.prepareStatement("SELECT id FROM feed_entry WHERE feed_id = ? AND guid = ?")
        ): st =>
          ResourceId.setUuid(st, 1, feedId)
          st.setString(2, it.guid)
          Using.resource(st.executeQuery()): rs =>
            if rs.next() then Some(rs.getLong(1)) else None
        fromDb.foreach(id => cache.entryGuid.put((feedId, it.guid), id))
        fromDb
    existingId match
      case Some(entryId) =>
        val existingContent = cache.entryContent.get(entryId).orElse:
          Using.resource(
            c.prepareStatement("SELECT title, content, content_mime FROM feed_entry_content WHERE entry_id = ?")
          ): st =>
            st.setLong(1, entryId)
            Using.resource(st.executeQuery()): rs =>
              if rs.next() then
                val p = press.backend.cache.EntryContentPayload(
                  Option(rs.getString(1)),
                  Option(rs.getString(2)),
                  Option(rs.getString(3))
                )
                cache.entryContent.put(entryId, p)
                Some(p)
              else None

        val contentMatches = existingContent.exists: ec =>
          ec.title == it.title && ec.content == it.content && ec.contentMime == it.contentMime

        if !contentMatches then
          Using.resource(
            c.prepareStatement(
              """UPDATE feed_entry SET url = ?, author = ?, published = ? WHERE id = ?""".stripMargin
            )
          ): st =>
            st.setString(1, it.url.orNull)
            st.setString(2, it.author.orNull)
            it.published match
              case None => st.setNull(3, java.sql.Types.TIMESTAMP)
              case Some(inst) => st.setTimestamp(3, Timestamp.from(inst))
            st.setLong(4, entryId)
            val _ = st.executeUpdate()
            ()
          val updContent = Using.resource(
            c.prepareStatement(
              """UPDATE feed_entry_content SET title = ?, content = ?, content_mime = ?
                |WHERE entry_id = ?""".stripMargin
            )
          ): st =>
            st.setString(1, it.title.orNull)
            st.setString(2, it.content.orNull)
            st.setString(3, it.contentMime.orNull)
            st.setLong(4, entryId)
            st.executeUpdate()
          if updContent == 0 then
            Using.resource(
              c.prepareStatement(
                """INSERT INTO feed_entry_content (entry_id, title, content, content_mime)
                  |VALUES (?, ?, ?, ?)""".stripMargin
              )
            ): st =>
              st.setLong(1, entryId)
              st.setString(2, it.title.orNull)
              st.setString(3, it.content.orNull)
              st.setString(4, it.contentMime.orNull)
              val _ = st.executeUpdate()
              ()
          cache.entryContent.put(
            entryId,
            press.backend.cache.EntryContentPayload(it.title, it.content, it.contentMime)
          )
          UpsertAction.Updated
        else UpsertAction.Unchanged
      case None =>
        val entryId = Using.resource(
          c.prepareStatement(
            """INSERT INTO feed_entry (feed_id, guid, url, author, published)
              |VALUES (?, ?, ?, ?, ?)""".stripMargin,
            java.sql.Statement.RETURN_GENERATED_KEYS
          )
        ): st =>
          ResourceId.setUuid(st, 1, feedId)
          st.setString(2, it.guid)
          st.setString(3, it.url.orNull)
          st.setString(4, it.author.orNull)
          it.published match
            case None => st.setNull(5, java.sql.Types.TIMESTAMP)
            case Some(inst) => st.setTimestamp(5, Timestamp.from(inst))
          val _ = st.executeUpdate()
          Using.resource(st.getGeneratedKeys): k =>
            val _ = k.next()
            k.getLong(1)
        Using.resource(
          c.prepareStatement(
            """INSERT INTO feed_entry_content (entry_id, title, content, content_mime)
              |VALUES (?, ?, ?, ?)""".stripMargin
          )
        ): st =>
          st.setLong(1, entryId)
          st.setString(2, it.title.orNull)
          st.setString(3, it.content.orNull)
          st.setString(4, it.contentMime.orNull)
          val _ = st.executeUpdate()
          ()
        cache.entryGuid.put((feedId, it.guid), entryId)
        cache.entryContent.put(
          entryId,
          press.backend.cache.EntryContentPayload(it.title, it.content, it.contentMime)
        )
        UpsertAction.Inserted

  def markEntryByStatusId(c: Connection, userId: UUID, statusId: Long, read: Boolean): Boolean =
    Using.resource(
      c.prepareStatement(
        "UPDATE feed_entry_status SET is_read = ? WHERE id = ? AND user_id = ?"
      )
    ): st =>
      st.setBoolean(1, read)
      st.setLong(2, statusId)
      ResourceId.setUuid(st, 3, userId)
      st.executeUpdate() > 0

  def markEntryByEntryAndSubscription(
      c: Connection,
      userId: UUID,
      subscriptionId: UUID,
      entryId: Long,
      read: Boolean
  ): Boolean =
    val ok = Using.resource(
      c.prepareStatement(
        """SELECT 1 FROM feed_subscription fs
          |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
          |WHERE fs.id = ? AND fs.user_id = ? AND fe.id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, subscriptionId)
      ResourceId.setUuid(st, 2, userId)
      st.setLong(3, entryId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()
    if !ok then return false
    val existing = Using.resource(
      c.prepareStatement(
        """SELECT id FROM feed_entry_status
          |WHERE user_id = ? AND subscription_id = ? AND entry_id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      ResourceId.setUuid(st, 2, subscriptionId)
      st.setLong(3, entryId)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then Some(rs.getLong(1)) else None
    existing match
      case Some(_) =>
        Using.resource(
          c.prepareStatement(
            """UPDATE feed_entry_status SET is_read = ?
              |WHERE user_id = ? AND subscription_id = ? AND entry_id = ?""".stripMargin
          )
        ): st =>
          st.setBoolean(1, read)
          ResourceId.setUuid(st, 2, userId)
          ResourceId.setUuid(st, 3, subscriptionId)
          st.setLong(4, entryId)
          st.executeUpdate() > 0
      case None =>
        Using.resource(
          c.prepareStatement(
            """INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
              |VALUES (?, ?, ?, ?, FALSE)""".stripMargin
          )
        ): st =>
          ResourceId.setUuid(st, 1, userId)
          ResourceId.setUuid(st, 2, subscriptionId)
          st.setLong(3, entryId)
          st.setBoolean(4, read)
          val _ = st.executeUpdate()
          ()
        true

  enum EntryScope:
    case All, Starred
    case Category(subscriptionIds: List[UUID])

  private val subscriptionFilterPredicate =
    """ AND (
      |  TRIM(COALESCE(fs.filter, '')) = ''
      |  OR COALESCE(fec.title, '') LIKE ('%' || fs.filter || '%')
      |  OR COALESCE(fec.content, '') LIKE ('%' || fs.filter || '%')
      |) """.stripMargin.replace('\n', ' ')

  def subscriptionIdsAll(c: Connection, userId: UUID): List[UUID] =
    Using.resource(
      c.prepareStatement("SELECT id FROM feed_subscription WHERE user_id = ? ORDER BY id")
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[UUID]
        while rs.next() do b += ResourceId.getUuid(rs, 1)
        b.result()

  def listEntries(
      c: Connection,
      userId: UUID,
      scope: EntryScope,
      readType: String,
      newerThan: Option[Long],
      offset: Int,
      fetchLimit: Int,
      order: String,
      keywords: Option[String],
      excludedSubscriptionIds: Option[List[UUID]],
      tag: Option[String],
      includeContent: Boolean
  ): (List[Entry], Boolean) =
    val safeLimit = fetchLimit.max(0)
    val safeOffset = offset.max(0)
    val scopeSubIds: Option[List[UUID]] = scope match
      case EntryScope.Category(ids) => Some(ids)
      case _ => None
    if safeLimit == 0 || scopeSubIds.contains(Nil) then return (Nil, false)

    val ignoredRead =
      scope == EntryScope.Starred || keywords.exists(_.trim.nonEmpty) || tag.exists(_.trim.nonEmpty)
    val isStarred = scope == EntryScope.Starred
    val isReadOnly = !isStarred && readType == "READ" && !ignoredRead
    val ord = if order.equalsIgnoreCase("ASC") then "ASC" else "DESC"
    val kw = keywords.map(_.trim).filter(_.nonEmpty)
    val kwPat = kw.map(k => s"%${k.replace("%", "\\%").replace("_", "\\_")}%")
    val excl = excludedSubscriptionIds.filter(_.nonEmpty)
    val hasSubFilter = JdbcFeedSubscriptionRepository.hasAnyFilter(c, userId, scopeSubIds)
    val useDeferredContentJoin = !hasSubFilter && kwPat.isEmpty
    val contentSel = if includeContent then "fec.content" else "CAST(NULL AS CLOB)"
    val sql = StringBuilder()

    def appendWhereFilters(sb: StringBuilder): Unit =
      scope match
        case EntryScope.All | EntryScope.Starred =>
          ()
        case EntryScope.Category(ids) =>
          val placeholders = List.fill(ids.size)("?").mkString(",")
          val _ = sb.append(s" AND fs.id IN ($placeholders) ")
      readType match
        case "UNREAD" if !ignoredRead =>
          val _ = sb.append(" AND (fes.id IS NULL OR fes.is_read = FALSE) ")
        case "READ" if !ignoredRead =>
          val _ = sb.append(" AND fes.is_read = TRUE ")
        case _ =>
          ()
      if hasSubFilter then
        val _ = sb.append(subscriptionFilterPredicate)
      newerThan.foreach: _ =>
        val _ = sb.append(" AND COALESCE(fe.published, fe.inserted_at) > ? ")
      kwPat.foreach: _ =>
        val _ = sb.append(" AND (fec.title LIKE ? ESCAPE '\\' OR fec.content LIKE ? ESCAPE '\\') ")
      tag.foreach: _ =>
        val _ = sb.append(
          """ AND EXISTS (SELECT 1 FROM feed_entry_tag ft
            |WHERE ft.user_id = ? AND ft.entry_id = fe.id AND ft.tag = ?) """.stripMargin
        )
      excl.foreach: xs =>
        val placeholders = List.fill(xs.size)("?").mkString(",")
        val _ = sb.append(s" AND fs.id NOT IN ($placeholders) ")

    val statusJoinKind = if isReadOnly then "JOIN" else "LEFT JOIN"
    val fromWhereInner =
      if isStarred then
        """FROM feed_entry_status fes
          |JOIN feed_entry fe ON fe.id = fes.entry_id
          |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
          |JOIN feed f ON f.id = fs.feed_id
          |WHERE fes.user_id = ? AND fes.starred = TRUE """.stripMargin
      else
        s"""FROM feed_entry fe
          |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id
          |JOIN feed f ON f.id = fs.feed_id
          |$statusJoinKind feed_entry_status fes
          | ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
          |WHERE fs.user_id = ? """.stripMargin

    val fromWhereWithContent =
      if isStarred then
        """FROM feed_entry_status fes
          |JOIN feed_entry fe ON fe.id = fes.entry_id
          |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
          |JOIN feed f ON f.id = fs.feed_id
          |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
          |WHERE fes.user_id = ? AND fes.starred = TRUE """.stripMargin
      else
        s"""FROM feed_entry fe
          |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id
          |JOIN feed f ON f.id = fs.feed_id
          |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
          |$statusJoinKind feed_entry_status fes
          | ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
          |WHERE fs.user_id = ? """.stripMargin

    if useDeferredContentJoin then
      val _ = sql.append(
        s"""SELECT p.entry_id, p.status_id, p.guid, fec.title, p.url,
          |p.is_read, p.starred, p.author, p.published, p.inserted_at,
          |$contentSel, p.sub_title, p.rss_url, p.sub_id
          |FROM (
          |SELECT fe.id AS entry_id, fes.id AS status_id, fe.guid, fe.url,
          |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.is_read END AS is_read,
          |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.starred END AS starred,
          |fe.author, fe.published, fe.inserted_at,
          |COALESCE(fe.published, fe.inserted_at) AS sort_ts,
          |fs.title AS sub_title, f.rss_url, fs.id AS sub_id
          |$fromWhereInner""".stripMargin
      )
      appendWhereFilters(sql)
      val _ = sql.append(s" ORDER BY COALESCE(fe.published, fe.inserted_at) $ord, fe.id $ord ")
      val _ = sql.append(" LIMIT ? OFFSET ? ")
      val _ = sql.append(
        s""") p
          |LEFT JOIN feed_entry_content fec ON fec.entry_id = p.entry_id
          |ORDER BY p.sort_ts $ord, p.entry_id $ord """.stripMargin
      )
    else
      val _ = sql.append(
        s"""SELECT fe.id, fes.id, fe.guid, fec.title, fe.url,
          |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.is_read END,
          |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.starred END,
          |fe.author, fe.published, fe.inserted_at, $contentSel, fs.title, f.rss_url, fs.id
          |$fromWhereWithContent""".stripMargin
      )
      appendWhereFilters(sql)
      val _ = sql.append(s" ORDER BY COALESCE(fe.published, fe.inserted_at) $ord, fe.id $ord ")
      val _ = sql.append(" LIMIT ? OFFSET ? ")

    Using.resource(c.prepareStatement(sql.toString)): st =>
      var i = 1
      ResourceId.setUuid(st, i, userId)
      i += 1
      scope match
        case EntryScope.Category(ids) =>
          ids.foreach: id =>
            ResourceId.setUuid(st, i, id)
            i += 1
        case _ => ()
      newerThan.foreach: millis =>
        st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(millis)))
        i += 1
      kwPat.foreach: pat =>
        st.setString(i, pat)
        i += 1
        st.setString(i, pat)
        i += 1
      tag.foreach: t =>
        ResourceId.setUuid(st, i, userId)
        i += 1
        st.setString(i, t)
        i += 1
      excl.foreach: xs =>
        xs.foreach: id =>
          ResourceId.setUuid(st, i, id)
          i += 1
      st.setInt(i, safeLimit)
      i += 1
      st.setInt(i, safeOffset)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[Entry]
        while rs.next() do
          val entryId = rs.getLong(1)
          val statusId = rs.getLong(2)
          val hasStatus = !rs.wasNull()
          val published = Option(rs.getTimestamp(9)).orElse(Option(rs.getTimestamp(10))).map(_.toInstant.toEpochMilli)
          val rssUrl = rs.getString(13)
          val subId = ResourceId.getUuid(rs, 14)
          val idStr =
            if hasStatus then EntryRef.Status(statusId).wireId
            else EntryRef.Synthetic(entryId, subId).wireId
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
            feedId = Some(subId.toString),
            iconUrl = None
          )
        val rows = b.result()
        val hasMore = rows.length > fetchLimit - 1
        val trimmed = if hasMore then rows.dropRight(1) else rows
        (trimmed, hasMore)

  private def resolveEntryContent(
      c: Connection,
      entryId: Long
  ): Option[press.backend.cache.EntryContentPayload] =
    val cache = press.backend.cache.PressCache.current
    cache.entryContent.get(entryId).orElse:
      Using.resource(
        c.prepareStatement("SELECT title, content, content_mime FROM feed_entry_content WHERE entry_id = ?")
      ): st =>
        st.setLong(1, entryId)
        Using.resource(st.executeQuery()): rs =>
          if rs.next() then
            val payload = press.backend.cache.EntryContentPayload(
              Option(rs.getString(1)),
              Option(rs.getString(2)),
              Option(rs.getString(3))
            )
            cache.entryContent.put(entryId, payload)
            Some(payload)
          else None

  def findEntryForUser(c: Connection, userId: UUID, rawId: String): Option[Entry] =
    def mapRow(rs: java.sql.ResultSet): Entry =
      val entryId = rs.getLong(1)
      val statusId = rs.getLong(2)
      val hasStatus = !rs.wasNull()
      val published = Option(rs.getTimestamp(8)).orElse(Option(rs.getTimestamp(9))).map(_.toInstant.toEpochMilli)
      val rssUrl = rs.getString(11)
      val subId = ResourceId.getUuid(rs, 12)
      val idStr =
        if hasStatus then EntryRef.Status(statusId).wireId
        else EntryRef.Synthetic(entryId, subId).wireId
      val payload = resolveEntryContent(c, entryId)
      Entry(
        id = idStr,
        guid = Option(rs.getString(3)).filter(_.nonEmpty),
        title = payload.flatMap(_.title).filter(_.nonEmpty),
        url = Option(rs.getString(4)).filter(_.nonEmpty),
        read = rs.getBoolean(5),
        starred = rs.getBoolean(6),
        published = published,
        updated = None,
        tags = Nil,
        content = payload.flatMap(_.content).filter(_.nonEmpty),
        author = Option(rs.getString(7)).filter(_.nonEmpty),
        feedName = Option(rs.getString(10)).filter(_.nonEmpty),
        feedUrl = Option(rssUrl).filter(_.nonEmpty),
        feedId = Some(subId.toString),
        iconUrl = None
      )
    EntryRef.parse(rawId) match
      case Some(EntryRef.Synthetic(entryId, subId)) =>
        val sql =
          """SELECT fe.id, fes.id, fe.guid, fe.url,
            |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.is_read END,
            |CASE WHEN fes.id IS NULL THEN FALSE ELSE fes.starred END,
            |fe.author, fe.published, fe.inserted_at, fs.title, f.rss_url, fs.id
            |FROM feed_entry fe
            |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id AND fs.id = ? AND fs.user_id = ?
            |JOIN feed f ON f.id = fs.feed_id
            |LEFT JOIN feed_entry_status fes
            | ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
            |WHERE fe.id = ? """.stripMargin
        Using.resource(c.prepareStatement(sql)): st =>
          ResourceId.setUuid(st, 1, subId)
          ResourceId.setUuid(st, 2, userId)
          st.setLong(3, entryId)
          Using.resource(st.executeQuery()): rs =>
            if rs.next() then Some(mapRow(rs)) else None
      case Some(EntryRef.Status(statusId)) =>
        val sql =
          """SELECT fe.id, fes.id, fe.guid, fe.url,
            |fes.is_read, fes.starred,
            |fe.author, fe.published, fe.inserted_at, fs.title, f.rss_url, fs.id
            |FROM feed_entry_status fes
            |JOIN feed_entry fe ON fe.id = fes.entry_id
            |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
            |JOIN feed f ON f.id = fs.feed_id
            |WHERE fes.id = ? AND fes.user_id = ? """.stripMargin
        Using.resource(c.prepareStatement(sql)): st =>
          st.setLong(1, statusId)
          ResourceId.setUuid(st, 2, userId)
          Using.resource(st.executeQuery()): rs =>
            if rs.next() then Some(mapRow(rs)) else None
      case None => None

  def markScope(
      c: Connection,
      userId: UUID,
      scope: EntryScope,
      read: Boolean,
      olderThan: Option[Long],
      insertedBefore: Option[Long],
      keywords: Option[String],
      excludedSubscriptionIds: Option[List[UUID]]
  ): Unit =
    val subIds: List[UUID] = scope match
      case EntryScope.All => subscriptionIdsAll(c, userId)
      case EntryScope.Starred => subscriptionIdsAll(c, userId)
      case EntryScope.Category(ids) => ids
    val filtered = excludedSubscriptionIds match
      case Some(xs) if xs.nonEmpty => subIds.filter(id => !xs.contains(id))
      case _ => subIds
    if filtered.isEmpty then return ()
    val placeholders = List.fill(filtered.size)("?").mkString(",")
    val kw = keywords.map(_.trim).filter(_.nonEmpty)
    val kwPat = kw.map(k => s"%${k.replace("%", "\\%").replace("_", "\\_")}%")
    val hasSubFilter = JdbcFeedSubscriptionRepository.hasAnyFilter(c, userId, Some(filtered))
    val needsContentJoin = hasSubFilter || kwPat.nonEmpty
    val contentJoinSql =
      if needsContentJoin then "LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id\n"
      else ""
    val timeConds = StringBuilder()
    olderThan.foreach: _ =>
      val _ = timeConds.append(" AND COALESCE(fe.published, fe.inserted_at) < ? ")
    insertedBefore.foreach: _ =>
      val _ = timeConds.append(" AND fe.inserted_at < ? ")
    kwPat.foreach: _ =>
      val _ = timeConds.append(" AND (fec.title LIKE ? ESCAPE '\\' OR fec.content LIKE ? ESCAPE '\\') ")

    def runInsert(): Unit =
      val ins = StringBuilder()
      val _ = ins.append(
        s"""INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
          |SELECT fs.user_id, fs.id, fe.id, ?, FALSE
          |FROM feed_subscription fs
          |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
          |${contentJoinSql}LEFT JOIN feed_entry_status fes
          | ON fes.user_id = fs.user_id AND fes.subscription_id = fs.id AND fes.entry_id = fe.id
          |WHERE fs.user_id = ?
          |AND fs.id IN ($placeholders) AND fes.id IS NULL """.stripMargin
      )
      scope match
        case EntryScope.Starred =>
          val _ = ins.append(" AND 1=0 ")
        case _ =>
          ()
      if hasSubFilter then
        val _ = ins.append(subscriptionFilterPredicate)
      val _ = ins.append(timeConds.toString)
      Using.resource(c.prepareStatement(ins.toString)): st =>
        var i = 1
        st.setBoolean(i, read)
        i += 1
        ResourceId.setUuid(st, i, userId)
        i += 1
        filtered.foreach: sid =>
          ResourceId.setUuid(st, i, sid)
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
      val _ = upd.append(
        s"""UPDATE feed_entry_status SET is_read = ?
          |WHERE user_id = ?
          |AND subscription_id IN ($placeholders) """.stripMargin
      )
      scope match
        case EntryScope.Starred =>
          val _ = upd.append(" AND starred = TRUE ")
        case _ =>
          ()
      val _ = upd.append(
        s"""AND entry_id IN (
          |SELECT fe.id FROM feed_entry fe
          |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id
          |${contentJoinSql}WHERE fs.user_id = ? AND fs.id IN ($placeholders) """.stripMargin
      )
      if hasSubFilter then
        val _ = upd.append(subscriptionFilterPredicate)
      val _ = upd.append(timeConds.toString)
      val _ = upd.append(")")
      Using.resource(c.prepareStatement(upd.toString)): st =>
        var i = 1
        st.setBoolean(i, read)
        i += 1
        ResourceId.setUuid(st, i, userId)
        i += 1
        filtered.foreach: sid =>
          ResourceId.setUuid(st, i, sid)
          i += 1
        ResourceId.setUuid(st, i, userId)
        i += 1
        filtered.foreach: sid =>
          ResourceId.setUuid(st, i, sid)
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

  def findEntryIdByStatusId(c: Connection, userId: UUID, statusId: Long): Option[Long] =
    Using.resource(
      c.prepareStatement(
        "SELECT entry_id FROM feed_entry_status WHERE id = ? AND user_id = ?"
      )
    ): st =>
      st.setLong(1, statusId)
      ResourceId.setUuid(st, 2, userId)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then Some(rs.getLong(1)) else None

  def findSubscriptionIdByStatusId(c: Connection, userId: UUID, statusId: Long): Option[UUID] =
    Using.resource(
      c.prepareStatement(
        "SELECT subscription_id FROM feed_entry_status WHERE id = ? AND user_id = ?"
      )
    ): st =>
      st.setLong(1, statusId)
      ResourceId.setUuid(st, 2, userId)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then Some(ResourceId.getUuid(rs, 1)) else None

  def entryVisibleToUser(c: Connection, userId: UUID, entryId: Long): Boolean =
    Using.resource(
      c.prepareStatement(
        """SELECT 1 FROM feed_entry fe
          |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id AND fs.user_id = ?
          |WHERE fe.id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      st.setLong(2, entryId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()

  def setStarredByStatusId(
      c: Connection,
      userId: UUID,
      subscriptionId: UUID,
      statusId: Long,
      starred: Boolean
  ): Boolean =
    Using.resource(
      c.prepareStatement(
        """UPDATE feed_entry_status SET starred = ?
          |WHERE id = ? AND user_id = ? AND subscription_id = ?""".stripMargin
      )
    ): st =>
      st.setBoolean(1, starred)
      st.setLong(2, statusId)
      ResourceId.setUuid(st, 3, userId)
      ResourceId.setUuid(st, 4, subscriptionId)
      st.executeUpdate() > 0

  def setStarredForUserSubEntry(
      c: Connection,
      userId: UUID,
      subscriptionId: UUID,
      entryId: Long,
      starred: Boolean
  ): Boolean =
    val ok = Using.resource(
      c.prepareStatement(
        """SELECT 1 FROM feed_subscription fs
          |JOIN feed_entry fe ON fe.feed_id = fs.feed_id
          |WHERE fs.id = ? AND fs.user_id = ? AND fe.id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, subscriptionId)
      ResourceId.setUuid(st, 2, userId)
      st.setLong(3, entryId)
      Using.resource(st.executeQuery()): rs =>
        rs.next()
    if !ok then return false
    val existing = Using.resource(
      c.prepareStatement(
        """SELECT id FROM feed_entry_status
          |WHERE user_id = ? AND subscription_id = ? AND entry_id = ?""".stripMargin
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      ResourceId.setUuid(st, 2, subscriptionId)
      st.setLong(3, entryId)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then Some(rs.getLong(1)) else None
    existing match
      case Some(sid) =>
        Using.resource(
          c.prepareStatement("UPDATE feed_entry_status SET starred = ? WHERE id = ?")
        ): st =>
          st.setBoolean(1, starred)
          st.setLong(2, sid)
          st.executeUpdate() > 0
      case None =>
        Using.resource(
          c.prepareStatement(
            """INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
              |VALUES (?, ?, ?, FALSE, ?)""".stripMargin
          )
        ): st =>
          ResourceId.setUuid(st, 1, userId)
          ResourceId.setUuid(st, 2, subscriptionId)
          st.setLong(3, entryId)
          st.setBoolean(4, starred)
          val _ = st.executeUpdate()
          ()
        true

  def deleteTagsForUserEntry(c: Connection, userId: UUID, entryId: Long): Unit =
    Using.resource(
      c.prepareStatement("DELETE FROM feed_entry_tag WHERE user_id = ? AND entry_id = ?")
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      st.setLong(2, entryId)
      val _ = st.executeUpdate()
      ()

  def replaceTagsForUserEntry(c: Connection, userId: UUID, entryId: Long, tags: Seq[String]): Unit =
    deleteTagsForUserEntry(c, userId, entryId)
    tags.foreach: t =>
      val s = t.trim
      if s.nonEmpty then
        Using.resource(
          c.prepareStatement(
            "INSERT INTO feed_entry_tag (user_id, entry_id, tag) VALUES (?, ?, ?)"
          )
        ): st =>
          ResourceId.setUuid(st, 1, userId)
          st.setLong(2, entryId)
          st.setString(3, s)
          val _ = st.executeUpdate()
          ()

  def listDistinctTagsForUser(c: Connection, userId: UUID): List[String] =
    Using.resource(
      c.prepareStatement(
        "SELECT DISTINCT tag FROM feed_entry_tag WHERE user_id = ? ORDER BY LOWER(tag)"
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[String]
        while rs.next() do b += rs.getString(1)
        b.result()

  final case class GreaderItemCandidate(
      entryId: Long,
      subscriptionId: UUID,
      statusIdOpt: Option[Long]
  )

  def ensureEntryStatusRow(c: Connection, userId: UUID, subscriptionId: UUID, entryId: Long): Long =
    ensureEntryStatusRows(c, userId, Seq((subscriptionId, entryId)))((subscriptionId, entryId))

  def ensureEntryStatusRows(
      c: Connection,
      userId: UUID,
      pairs: Seq[(UUID, Long)]
  ): Map[(UUID, Long), Long] =
    val distinctPairs = pairs.distinct
    if distinctPairs.isEmpty then Map.empty
    else
      val prevAutoCommit = c.getAutoCommit
      if prevAutoCommit then c.setAutoCommit(false)
      try
        val result = Map.newBuilder[(UUID, Long), Long]
        Using.resource(
          c.prepareStatement(
            """SELECT id FROM feed_entry_status WHERE user_id = ? AND subscription_id = ? AND entry_id = ?"""
          )
        ): selectSt =>
          Using.resource(
            c.prepareStatement(
              """INSERT INTO feed_entry_status (user_id, subscription_id, entry_id, is_read, starred)
                |VALUES (?, ?, ?, FALSE, FALSE)""".stripMargin,
              java.sql.Statement.RETURN_GENERATED_KEYS
            )
          ): insertSt =>
            distinctPairs.foreach: (subscriptionId, entryId) =>
              ResourceId.setUuid(selectSt, 1, userId)
              ResourceId.setUuid(selectSt, 2, subscriptionId)
              selectSt.setLong(3, entryId)
              val existingId = Using.resource(selectSt.executeQuery()): rs =>
                if rs.next() then Some(rs.getLong(1)) else None
              val statusId = existingId.getOrElse:
                ResourceId.setUuid(insertSt, 1, userId)
                ResourceId.setUuid(insertSt, 2, subscriptionId)
                insertSt.setLong(3, entryId)
                val _ = insertSt.executeUpdate()
                Using.resource(insertSt.getGeneratedKeys): k =>
                  val _ = k.next()
                  k.getLong(1)
              result += ((subscriptionId, entryId) -> statusId)
        if prevAutoCommit then c.commit()
        result.result()
      catch
        case e: Exception =>
          if prevAutoCommit then c.rollback()
          throw e
      finally
        if prevAutoCommit then c.setAutoCommit(true)

  def greaderListItemCandidates(
      c: Connection,
      userId: UUID,
      restrictSubscriptionIds: Option[List[UUID]],
      onlyStarred: Boolean,
      excludeRead: Boolean,
      newerThanMs: Option[Long],
      offset: Int,
      fetchLimit: Int
  ): List[GreaderItemCandidate] =
    val lim = fetchLimit.max(0)
    val off = offset.max(0)
    if lim == 0 || restrictSubscriptionIds.contains(Nil) then return Nil
    val hasSubFilter = JdbcFeedSubscriptionRepository.hasAnyFilter(c, userId, restrictSubscriptionIds)
    val contentJoin =
      if hasSubFilter then "LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id\n"
      else ""
    val sql = StringBuilder()
    if onlyStarred then
      val _ = sql.append(
        s"""SELECT fe.id, fs.id, fes.id
          |FROM feed_entry_status fes
          |JOIN feed_entry fe ON fe.id = fes.entry_id
          |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
          |${contentJoin}WHERE fes.user_id = ? AND fes.starred = TRUE """.stripMargin
      )
    else
      val _ = sql.append(
        s"""SELECT fe.id, fs.id, fes.id
          |FROM feed_entry fe
          |JOIN feed_subscription fs ON fs.feed_id = fe.feed_id AND fs.user_id = ?
          |${contentJoin}LEFT JOIN feed_entry_status fes
          | ON fes.entry_id = fe.id AND fes.user_id = fs.user_id AND fes.subscription_id = fs.id
          |WHERE fs.user_id = ? """.stripMargin
      )
    restrictSubscriptionIds match
      case Some(ids) =>
        val placeholders = List.fill(ids.size)("?").mkString(",")
        val _ = sql.append(s" AND fs.id IN ($placeholders) ")
      case None => ()
    if excludeRead then
      val _ = sql.append(
        if onlyStarred then " AND fes.is_read = FALSE "
        else " AND (fes.id IS NULL OR fes.is_read = FALSE) "
      )
    newerThanMs.foreach: _ =>
      val _ = sql.append(" AND COALESCE(fe.published, fe.inserted_at) > ? ")
    if hasSubFilter then
      val _ = sql.append(subscriptionFilterPredicate)
    val _ = sql.append(" ORDER BY COALESCE(fe.published, fe.inserted_at) DESC, fe.id DESC ")
    val _ = sql.append(" LIMIT ? OFFSET ? ")
    Using.resource(c.prepareStatement(sql.toString)): st =>
      var i = 1
      ResourceId.setUuid(st, i, userId)
      i += 1
      if !onlyStarred then
        ResourceId.setUuid(st, i, userId)
        i += 1
      restrictSubscriptionIds.foreach: ids =>
        ids.foreach: id =>
          ResourceId.setUuid(st, i, id)
          i += 1
      newerThanMs.foreach: ms =>
        st.setTimestamp(i, Timestamp.from(Instant.ofEpochMilli(ms)))
        i += 1
      st.setInt(i, lim)
      i += 1
      st.setInt(i, off)
      Using.resource(st.executeQuery()): rs =>
        val b = List.newBuilder[GreaderItemCandidate]
        while rs.next() do
          val sid = rs.getLong(3)
          val hasSt = !rs.wasNull()
          b += GreaderItemCandidate(
            entryId = rs.getLong(1),
            subscriptionId = ResourceId.getUuid(rs, 2),
            statusIdOpt = if hasSt then Some(sid) else None
          )
        b.result()

  final case class GreaderEntryRow(
      statusId: Long,
      entryId: Long,
      subscriptionId: UUID,
      title: Option[String],
      url: Option[String],
      author: Option[String],
      published: Option[java.sql.Timestamp],
      insertedAt: java.sql.Timestamp,
      feedTitle: String,
      feedLink: Option[String],
      rssUrl: String,
      content: Option[String],
      categoryLabel: Option[String],
      isRead: Boolean,
      starred: Boolean
  )

  def greaderEntriesByStatusIds(c: Connection, userId: UUID, statusIds: Seq[Long]): List[GreaderEntryRow] =
    val distinctIds = statusIds.distinct
    if distinctIds.isEmpty then Nil
    else
      val placeholders = List.fill(distinctIds.size)("?").mkString(",")
      Using.resource(
        c.prepareStatement(
          s"""SELECT fes.id, fe.id, fs.id, fec.title, fe.url, fe.author, fe.published, fe.inserted_at, fs.title, f.link, f.rss_url,
            |fec.content, fc.name, fes.is_read, fes.starred
            |FROM feed_entry_status fes
            |JOIN feed_entry fe ON fe.id = fes.entry_id
            |JOIN feed_subscription fs ON fs.id = fes.subscription_id AND fs.user_id = fes.user_id
            |JOIN feed f ON f.id = fs.feed_id
            |LEFT JOIN feed_entry_content fec ON fec.entry_id = fe.id
            |LEFT JOIN feed_category fc ON fc.id = fs.category_id AND fc.user_id = fs.user_id
            |WHERE fes.user_id = ? AND fes.id IN ($placeholders) """.stripMargin
        )
      ): st =>
        ResourceId.setUuid(st, 1, userId)
        var i = 2
        distinctIds.foreach: sid =>
          st.setLong(i, sid)
          i += 1
        Using.resource(st.executeQuery()): rs =>
          val b = List.newBuilder[GreaderEntryRow]
          while rs.next() do
            b += GreaderEntryRow(
              statusId = rs.getLong(1),
              entryId = rs.getLong(2),
              subscriptionId = ResourceId.getUuid(rs, 3),
              title = Option(rs.getString(4)).filter(_.nonEmpty),
              url = Option(rs.getString(5)).filter(_.nonEmpty),
              author = Option(rs.getString(6)).filter(_.nonEmpty),
              published = Option(rs.getTimestamp(7)),
              insertedAt = rs.getTimestamp(8),
              feedTitle = rs.getString(9),
              feedLink = Option(rs.getString(10)).filter(_.nonEmpty),
              rssUrl = rs.getString(11),
              content = Option(rs.getString(12)).filter(_.nonEmpty),
              categoryLabel = Option(rs.getString(13)).filter(_.nonEmpty),
              isRead = rs.getBoolean(14),
              starred = rs.getBoolean(15)
            )
          b.result()
