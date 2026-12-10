package press.backend.greader

import press.backend.api.AuthUser
import press.backend.repository.jdbc.JdbcFeedCategoryRepository
import press.backend.repository.jdbc.JdbcFeedEntryRepository
import press.backend.repository.jdbc.JdbcFeedEntryRepository.EntryScope
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.repository.jdbc.ResourceId
import press.backend.security.Passwords
import press.backend.service.FeedService
import press.backend.service.OpmlService
import press.backend.metrics.PressMetrics
import press.backend.realtime.UiUpdateNotifier
import spray.json.*

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import scala.util.Using
import scala.util.matching.Regex

object GReaderService:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  val ReadingListStream: String = "user/-/state/com.google/reading-list"
  val StarredStream: String = "user/-/state/com.google/starred"
  val ReadStateStream: String = "user/-/state/com.google/read"
  val UncategorizedFolderStreamName: String = "All"
  private val UncategorizedDisplayLabel = "Uncategorized"

  private val feedStreamPat: Regex =
    """^feed/([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})$""".r
  private val itemTagPat: Regex = """tag:google\.com,2005:reader/item/([0-9a-fA-F]+)""".r

  def clientLogin(ds: DataSource, sessions: GReaderSessionStore, email: String, passwd: String): String =
    val user = email.trim
    val p = passwd
    if user.isEmpty || p.isEmpty then
      PressMetrics.current.recordGReaderLogin(success = false)
      "Error=BadRequest\n"
    else
      Using.resource(ds.getConnection): c =>
        JdbcUserRepository.findGReaderCredentials(c, user) match
          case None =>
            PressMetrics.current.recordGReaderLogin(success = false)
            "Error=BadRequest\n"
          case Some(gc) =>
            if gc.disabled then
              PressMetrics.current.recordGReaderLogin(success = false)
              "Error=BadRequest\n"
            else if !Passwords.verify(p, gc.readerPasswordHash, gc.readerSalt) then
              PressMetrics.current.recordGReaderLogin(success = false)
              "Error=BadRequest\n"
            else
              val authKey = sessions.createSession(gc.id, gc.name)
              val wireAuth = authKey.replace('|', '/')
              PressMetrics.current.recordGReaderLogin(success = true)
              s"SID=$wireAuth\nLSID=null\nAuth=$wireAuth\n"

  def userInfoJson(ds: DataSource, userId: UUID): String =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findById(c, userId) match
        case None =>
          JsObject(
            "userId" -> JsString(""),
            "userName" -> JsString(""),
            "userProfileId" -> JsString(""),
            "userEmail" -> JsString("")
          ).compactPrint
        case Some(u) =>
          val mail = u.email.getOrElse("")
          JsObject(
            "userId" -> JsString(u.name),
            "userName" -> JsString(u.name),
            "userProfileId" -> JsString(u.name),
            "userEmail" -> JsString(mail)
          ).compactPrint

  def labelStreamId(categoryName: String): String =
    val enc = URLEncoder.encode(categoryName, StandardCharsets.UTF_8).replace("+", "%20")
    s"user/-/label/$enc"

  def parseLabelStream(stream: String): Option[String] =
    val p = "user/-/label/"
    if stream.startsWith(p) then
      try
        Some(URLDecoder.decode(stream.substring(p.length), StandardCharsets.UTF_8))
      catch
        case _: Exception => None
    else None

  def authUser(ds: DataSource, userId: UUID): Option[AuthUser] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findById(c, userId).map: u =>
        AuthUser(u.id, u.name, JdbcUserRepository.isAdmin(c, u.id), u.passwordChangeRequired)

  private def uncategorizedCategoryEntry: JsObject =
    JsObject(
      "id" -> JsString(labelStreamId(UncategorizedFolderStreamName)),
      "label" -> JsString(UncategorizedDisplayLabel)
    )

  def subscriptionListJson(ds: DataSource, userId: UUID): String =
    Using.resource(ds.getConnection): c =>
      val subs = JdbcFeedSubscriptionRepository.listByUser(c, userId)
      val cats = JdbcFeedCategoryRepository.listByUser(c, userId).map(x => x.id -> x).toMap
      val arr = JsArray(subs.map: s =>
        val catJs: Vector[JsValue] = s.categoryId.flatMap(cats.get) match
          case None => Vector(uncategorizedCategoryEntry)
          case Some(row) =>
            Vector(
              JsObject(
                "id" -> JsString(labelStreamId(row.name)),
                "label" -> JsString(row.name)
              )
            )
        JsObject(
          "id" -> JsString(s"feed/${s.id}"),
          "title" -> JsString(s.title),
          "categories" -> JsArray(catJs),
          "url" -> JsString(s.rssUrl),
          "htmlUrl" -> JsString(resolveHtmlUrl(feedLinkForFeed(c, s.feedId), s.rssUrl))
        )
      .toVector)
      JsObject("subscriptions" -> arr).compactPrint

  private def feedLinkForFeed(c: java.sql.Connection, feedId: UUID): Option[String] =
    Using.resource(c.prepareStatement("SELECT link FROM feed WHERE id = ?")): st =>
      ResourceId.setUuid(st, 1, feedId)
      Using.resource(st.executeQuery()): rs =>
        if !rs.next() then None
        else Option(rs.getString(1)).filter(_.nonEmpty)

  private[backend] def resolveHtmlUrl(feedLink: Option[String], rssUrl: String): String =
    val rssTrim = rssUrl.trim
    val candidateOpt = feedLink.map(_.trim).filter(_.nonEmpty)
    candidateOpt match
      case Some(link) if link != rssTrim =>
        parseHttpUri(link) match
          case Some(uri) if !looksLikeFeedUrl(uri) => link
          case Some(uri) => originRootOf(uri).orElse(parseHttpUri(rssTrim).flatMap(originRootOf)).getOrElse(rssTrim)
          case None => parseHttpUri(rssTrim).flatMap(originRootOf).getOrElse(rssTrim)
      case _ =>
        parseHttpUri(rssTrim).flatMap(originRootOf).getOrElse(rssTrim)

  private def parseHttpUri(raw: String): Option[java.net.URI] =
    scala.util.Try(java.net.URI.create(raw)).toOption.filter: uri =>
      val scheme = Option(uri.getScheme).map(_.toLowerCase(java.util.Locale.ROOT)).getOrElse("")
      (scheme == "http" || scheme == "https") && Option(uri.getHost).exists(_.trim.nonEmpty)

  private def originRootOf(uri: java.net.URI): Option[String] =
    scala.util.Try(
      new java.net.URI(
        uri.getScheme.toLowerCase(java.util.Locale.ROOT),
        null,
        uri.getHost,
        uri.getPort,
        "/",
        null,
        null
      ).toString
    ).toOption

  private def looksLikeFeedUrl(uri: java.net.URI): Boolean =
    val normPath = Option(uri.getRawPath).getOrElse("").toLowerCase(java.util.Locale.ROOT).stripSuffix("/")
    normPath == "/rss" ||
      normPath == "/feed" ||
      normPath == "/feeds" ||
      normPath == "/atom" ||
      normPath == "/rss2" ||
      normPath == "/rss.aspx" ||
      normPath == "/feed.aspx" ||
      normPath.endsWith(".xml") ||
      normPath.endsWith(".rss") ||
      normPath.endsWith(".atom") ||
      normPath.endsWith("/rss") ||
      normPath.endsWith("/feed") ||
      normPath.endsWith("/atom") ||
      normPath.contains("/rss/")

  def tagListJson(ds: DataSource, userId: UUID): String =
    Using.resource(ds.getConnection): c =>
      val cats = JdbcFeedCategoryRepository.listByUser(c, userId)
      val system: Vector[JsObject] = Vector(
        JsObject("id" -> JsString(StarredStream)),
        JsObject("id" -> JsString(ReadingListStream)),
        JsObject(
          "id" -> JsString(labelStreamId(UncategorizedFolderStreamName)),
          "type" -> JsString("folder")
        )
      )
      val folders = cats.map: row =>
        JsObject(
          "id" -> JsString(labelStreamId(row.name)),
          "type" -> JsString("folder")
        )
      JsObject("tags" -> JsArray((system ++ folders).toVector)).compactPrint

  def unreadCountJson(ds: DataSource, userId: UUID, allParam: Option[String]): String =
    val includeZero =
      allParam.exists: a =>
        val t = a.trim
        t == "1" || t.equalsIgnoreCase("true")
    Using.resource(ds.getConnection): c =>
      val subs = JdbcFeedSubscriptionRepository.listByUser(c, userId)
      val stats = press.backend.cache.PressCache.current.unreadStatsForSubscriptions(userId, subs.map(_.id))(missing =>
        JdbcFeedSubscriptionRepository.unreadStatsBySubscriptions(c, userId, Some(missing))
      )
      val cats =
        press.backend.cache.PressCache.current.categoriesForUser(userId)(
          JdbcFeedCategoryRepository.listByUser(c, userId)
        )
      def unreadForSub(sid: UUID): Int = stats.get(sid).map(_._1).getOrElse(0)
      def newestMsForSub(sid: UUID): Option[Long] = stats.get(sid).flatMap(_._2)
      val out = List.newBuilder[JsObject]
      subs.foreach: s =>
        val cnt = unreadForSub(s.id)
        if includeZero || cnt > 0 then
          val usec =
            newestMsForSub(s.id).map(ms => JsString((ms * 1000L).toString)).getOrElse(JsString("0"))
          out += JsObject(
            "id" -> JsString(s"feed/${s.id}"),
            "count" -> JsNumber(cnt),
            "newestItemTimestampUsec" -> usec
          )
      cats.foreach: cat =>
        val tree = JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, cat.id)
        val inCat = subs.filter(s => s.categoryId.exists(tree.contains))
        val cnt = inCat.map(s => unreadForSub(s.id)).sum
        if includeZero || cnt > 0 then
          val newest =
            inCat.flatMap(s => newestMsForSub(s.id)).reduceOption(_ max _)
          val usec =
            newest.map(ms => JsString((ms * 1000L).toString)).getOrElse(JsString("0"))
          out += JsObject(
            "id" -> JsString(labelStreamId(cat.name)),
            "count" -> JsNumber(cnt),
            "newestItemTimestampUsec" -> usec
          )
      val uncatSubs = subs.filter(_.categoryId.isEmpty)
      if uncatSubs.nonEmpty then
        val ucnt = uncatSubs.map(s => unreadForSub(s.id)).sum
        if includeZero || ucnt > 0 then
          val newest =
            uncatSubs.flatMap(s => newestMsForSub(s.id)).reduceOption(_ max _)
          val usec =
            newest.map(ms => JsString((ms * 1000L).toString)).getOrElse(JsString("0"))
          out += JsObject(
            "id" -> JsString(labelStreamId(UncategorizedFolderStreamName)),
            "count" -> JsNumber(ucnt),
            "newestItemTimestampUsec" -> usec
          )
      val total = subs.map(s => unreadForSub(s.id)).sum
      val totalNewest = subs.flatMap(s => newestMsForSub(s.id)).reduceOption(_ max _)
      val totalUsec =
        totalNewest.map(ms => JsString((ms * 1000L).toString)).getOrElse(JsString("0"))
      out += JsObject(
        "id" -> JsString(ReadingListStream),
        "count" -> JsNumber(total),
        "newestItemTimestampUsec" -> totalUsec
      )
      JsObject("max" -> JsNumber(total), "unreadcounts" -> JsArray(out.result().toVector)).compactPrint

  private def restrictSubsForStream(
      c: java.sql.Connection,
      userId: UUID,
      stream: String
  ): Either[String, Option[List[UUID]]] =
    stream match
      case `ReadingListStream` => Right(None)
      case `StarredStream` => Right(None)
      case feedStreamPat(rawSubId) =>
        ResourceId.parse(rawSubId) match
          case None => Left("unknown stream")
          case Some(sid) =>
            if JdbcFeedSubscriptionRepository.findByIdForUser(c, userId, sid).isEmpty then
              Left("unknown stream")
            else Right(Some(List(sid)))
      case _ =>
        parseLabelStream(stream) match
          case None => Left("unknown stream")
          case Some(nm) =>
            JdbcFeedCategoryRepository.findByUserAndName(c, userId, nm) match
              case None =>
                if nm == UncategorizedFolderStreamName then
                  val ids =
                    JdbcFeedSubscriptionRepository
                      .listByUser(c, userId)
                      .filter(_.categoryId.isEmpty)
                      .map(_.id)
                  Right(Some(ids))
                else Right(Some(Nil))
              case Some(cat) =>
                val tree = JdbcFeedCategoryRepository.categorySubtreeIds(c, userId, cat.id).toSet
                val ids =
                  JdbcFeedSubscriptionRepository
                    .listByUser(c, userId)
                    .filter(s => s.categoryId.exists(tree.contains))
                    .map(_.id)
                Right(Some(ids))

  def streamItemsIdsJson(
      ds: DataSource,
      userId: UUID,
      stream: String,
      xt: Option[String],
      ot: Option[Long],
      n: Int,
      continuation: Option[String]
  ): String =
    val offset = continuation.flatMap(parseContinuation).getOrElse(0)
    val limit = n.max(1).min(5000) + 1
    Using.resource(ds.getConnection): c =>
      restrictSubsForStream(c, userId, stream) match
        case Left(_) => """{"itemRefs":[]}"""
        case Right(restr) =>
          restr match
            case Some(Nil) => """{"itemRefs":[]}"""
            case _ =>
              val onlyStarred = stream == StarredStream
              val excludeRead = xt.map(_.trim).contains(ReadStateStream)
              val newerMs = ot.map(_ * 1000)
              val candidates = JdbcFeedEntryRepository.greaderListItemCandidates(
                c,
                userId,
                restr,
                onlyStarred,
                excludeRead,
                newerMs,
                offset,
                limit
              )
              val hasMore = candidates.length > n.max(1).min(5000)
              val page = if hasMore then candidates.dropRight(1) else candidates
              val missingPairs = page.collect:
                case row if row.statusIdOpt.isEmpty => (row.subscriptionId, row.entryId)
              val ensured =
                if missingPairs.isEmpty then Map.empty[(UUID, Long), Long]
                else JdbcFeedEntryRepository.ensureEntryStatusRows(c, userId, missingPairs)
              val statusIds = page.map: row =>
                row.statusIdOpt.getOrElse(ensured((row.subscriptionId, row.entryId)))
              log.debug(
                "greaderStreamItemIds userId={} stream={} excludeRead={} ot={} returned={} ensured={} hasMore={}",
                userId.toString,
                FeedService.sanitizeForLog(stream, maxLen = 96),
                java.lang.Boolean.valueOf(excludeRead),
                ot.map(_.toString).getOrElse("none"),
                java.lang.Integer.valueOf(statusIds.size),
                java.lang.Integer.valueOf(ensured.size),
                java.lang.Boolean.valueOf(hasMore)
              )
              val refs = statusIds.map(id => JsObject("id" -> JsString(id.toString)))
              val base = JsObject("itemRefs" -> JsArray(refs.toVector))
              if hasMore then
                JsObject(base.fields + ("continuation" -> JsString(mkContinuation(offset + page.size)))).compactPrint
              else base.compactPrint

  private def mkContinuation(offset: Int): String = s"press-$offset"

  private def parseContinuation(c: String): Option[Int] =
    val t = c.trim
    if t.startsWith("press-") then t.drop("press-".length).toIntOption else None

  def streamItemsContentsJson(ds: DataSource, userId: UUID, itemTagValues: List[String]): String =
    val ids = itemTagValues.flatMap(parseItemHexToStatusId).distinct
    if ids.isEmpty then
      JsObject(
        "id" -> JsString(""),
        "updated" -> JsNumber(System.currentTimeMillis),
        "items" -> JsArray(Vector.empty)
      ).compactPrint
    else
      Using.resource(ds.getConnection): c =>
        val rows = JdbcFeedEntryRepository.greaderEntriesByStatusIds(c, userId, ids)
        val byId = rows.map(r => r.statusId -> r).toMap
        val items = ids.flatMap(byId.get).map(entryToJson)
        JsObject(
          "id" -> JsString(""),
          "updated" -> JsNumber(System.currentTimeMillis),
          "items" -> JsArray(items.toVector)
        ).compactPrint

  private def parseItemHexToStatusId(s: String): Option[Long] =
    val t = s.trim
    t match
      case itemTagPat(hex) =>
        scala.util.Try(java.lang.Long.parseUnsignedLong(hex, 16)).toOption
      case _ => None

  private def entryToJson(r: JdbcFeedEntryRepository.GreaderEntryRow): JsObject =
    val hex = f"${r.statusId}%016x"
    val tagId = s"tag:google.com,2005:reader/item/$hex"
    val pubSec = r.published.getOrElse(r.insertedAt).toInstant.getEpochSecond.toDouble
    val crawlMs = r.insertedAt.toInstant.toEpochMilli
    val href = r.url.orElse(r.feedLink).getOrElse(r.rssUrl)
    val summary = r.content.getOrElse("")
    val folderVec: Vector[JsValue] = r.categoryLabel match
      case Some(n) => Vector(JsString(labelStreamId(n)))
      case None => Vector(JsString(labelStreamId(UncategorizedFolderStreamName)))
    val stateVec: Vector[JsValue] =
      (if r.isRead then Vector(JsString(ReadStateStream)) else Vector.empty) ++
        (if r.starred then Vector(JsString(StarredStream)) else Vector.empty)
    val catVec: Vector[JsValue] = Vector(JsString(ReadingListStream)) ++ stateVec ++ folderVec
    JsObject(
      "id" -> JsString(tagId),
      "title" -> JsString(r.title.getOrElse("")),
      "author" -> r.author.map(JsString(_)).getOrElse(JsNull),
      "published" -> JsNumber(pubSec),
      "crawlTimeMsec" -> JsString(crawlMs.toString),
      "timestampUsec" -> JsString((crawlMs * 1000L).toString),
      "summary" -> JsObject("content" -> JsString(summary)),
      "alternate" -> JsArray(Vector(JsObject("href" -> JsString(href)))),
      "categories" -> JsArray(catVec),
      "origin" -> JsObject(
        "streamId" -> JsString(s"feed/${r.subscriptionId}"),
        "title" -> JsString(r.feedTitle)
      )
    )

  def editTag(
      ds: DataSource,
      userId: UUID,
      itemTags: List[String],
      addTags: Set[String],
      remTags: Set[String]
  ): Boolean =
    val statusIds = itemTags.flatMap(parseItemHexToStatusId).distinct
    val markRead = addTags.contains(ReadStateStream)
    val markUnread = remTags.contains(ReadStateStream)
    val addStar = addTags.contains(StarredStream)
    val remStar = remTags.contains(StarredStream)
    if statusIds.isEmpty || (!markRead && !markUnread && !addStar && !remStar) then false
    else
      Using.resource(ds.getConnection): c =>
        val prevAutoCommit = c.getAutoCommit
        if prevAutoCommit then c.setAutoCommit(false)
        var updated = 0
        try
          statusIds.foreach: sid =>
            var rowTouched = false
            if markRead && JdbcFeedEntryRepository.markEntryByStatusId(c, userId, sid, true) then rowTouched = true
            if markUnread && JdbcFeedEntryRepository.markEntryByStatusId(c, userId, sid, false) then rowTouched = true
            if addStar && markStarForStatus(c, userId, sid, starred = true) then rowTouched = true
            if remStar && markStarForStatus(c, userId, sid, starred = false) then rowTouched = true
            if rowTouched then updated += 1
          if prevAutoCommit then c.commit()
        catch
          case e: Exception =>
            if prevAutoCommit then c.rollback()
            throw e
        finally
          if prevAutoCommit then c.setAutoCommit(true)
        if updated > 0 then
          if markRead || markUnread then
            press.backend.cache.PressCache.current.invalidateUnreadStats(userId)
          UiUpdateNotifier.publishTreeAndEntries(userId, "greader.editTag")
          log.debug(
            "greaderEditTag userId={} requested={} updated={} markRead={} markUnread={} addStar={} remStar={}",
            userId.toString,
            java.lang.Integer.valueOf(statusIds.size),
            java.lang.Integer.valueOf(updated),
            java.lang.Boolean.valueOf(markRead),
            java.lang.Boolean.valueOf(markUnread),
            java.lang.Boolean.valueOf(addStar),
            java.lang.Boolean.valueOf(remStar)
          )
        else
          log.warn(
            "greaderEditTag unmatched userId={} requested={} markRead={} markUnread={} addStar={} remStar={}",
            userId.toString,
            java.lang.Integer.valueOf(statusIds.size),
            java.lang.Boolean.valueOf(markRead),
            java.lang.Boolean.valueOf(markUnread),
            java.lang.Boolean.valueOf(addStar),
            java.lang.Boolean.valueOf(remStar)
          )
        true

  private[greader] def tsToOlderThanMillis(rawTs: Long): Long =
    if rawTs > 10_000_000_000_000L then rawTs / 1000L + 1L
    else if rawTs > 10_000_000_000L then rawTs + 1L
    else rawTs * 1000L + 1000L

  def markAllAsRead(ds: DataSource, userId: UUID, stream: String, tsOpt: Option[Long]): Boolean =
    val s = stream.trim
    if s.isEmpty then false
    else
      Using.resource(ds.getConnection): c =>
        restrictSubsForStream(c, userId, s) match
          case Left(_) => false
          case Right(restr) =>
            val scopeOpt: Option[EntryScope] = restr match
              case None if s == StarredStream => Some(EntryScope.Starred)
              case None => Some(EntryScope.All)
              case Some(Nil) => None
              case Some(ids) => Some(EntryScope.Category(ids))
            val olderThanMs = tsOpt.filter(_ > 0L).map(tsToOlderThanMillis)
            scopeOpt.foreach: scope =>
              val prevAutoCommit = c.getAutoCommit
              if prevAutoCommit then c.setAutoCommit(false)
              try
                JdbcFeedEntryRepository.markScope(
                  c,
                  userId,
                  scope,
                  read = true,
                  olderThan = olderThanMs,
                  insertedBefore = None,
                  keywords = None,
                  excludedSubscriptionIds = None
                )
                if prevAutoCommit then c.commit()
              catch
                case e: Exception =>
                  if prevAutoCommit then c.rollback()
                  throw e
              finally
                if prevAutoCommit then c.setAutoCommit(true)
              press.backend.cache.PressCache.current.invalidateUnreadStats(userId)
              UiUpdateNotifier.publishTreeAndEntries(userId, "greader.markAllAsRead")
            log.debug(
              "greaderMarkAllAsRead userId={} stream={} ts={}",
              userId.toString,
              FeedService.sanitizeForLog(s, maxLen = 96),
              tsOpt.map(_.toString).getOrElse("none")
            )
            true

  private def markStarForStatus(c: java.sql.Connection, userId: UUID, statusId: Long, starred: Boolean): Boolean =
    Using.resource(
      c.prepareStatement(
        """SELECT subscription_id FROM feed_entry_status WHERE user_id = ? AND id = ?"""
      )
    ): st =>
      ResourceId.setUuid(st, 1, userId)
      st.setLong(2, statusId)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then
          val subId = ResourceId.getUuid(rs, 1)
          JdbcFeedEntryRepository.setStarredByStatusId(c, userId, subId, statusId, starred)
        else false

  def quickAdd(ds: DataSource, userId: UUID, quickaddUrl: String): String =
    val url = quickaddUrl.trim
    if url.isEmpty then """{"numResults":0,"error":"empty url"}"""
    else
      authUser(ds, userId) match
        case None => """{"numResults":0,"error":"user"}"""
        case Some(auth) =>
          FeedService.subscribeWithDiscoveredTitle(ds, auth, url, categoryId = None) match
            case Left(e) =>
              JsObject("numResults" -> JsNumber(0), "error" -> JsString(e.error)).compactPrint
            case Right(subId) =>
              UiUpdateNotifier.publishTreeAndEntries(userId, "greader.quickAdd")
              log.debug("greaderQuickAdd userId={} subscriptionId={}", userId.toString, subId.toString)
              JsObject("numResults" -> JsNumber(1), "streamId" -> JsString(s"feed/$subId")).compactPrint

  def subscriptionEdit(
      ds: DataSource,
      userId: UUID,
      postFields: Map[String, String]
  ): Boolean =
    val ac = postFields.getOrElse("ac", "")
    val s = postFields.getOrElse("s", "")
    val authOpt = authUser(ds, userId)
    if authOpt.isEmpty then false
    else
      val auth = authOpt.get
      ac match
        case "unsubscribe" =>
          s match
            case feedStreamPat(rawSid) =>
              ResourceId.parse(rawSid) match
                case None => false
                case Some(subId) =>
                  val ok = FeedService.unsubscribe(ds, auth, subId).isRight
                  if ok then
                    UiUpdateNotifier.publishTreeAndEntries(userId, "greader.subscriptionEdit")
                    log.debug("greaderSubscriptionEdit userId={} action=unsubscribe subscriptionId={}", userId.toString, subId.toString)
                  ok
            case _ => false
        case "edit" =>
          s match
            case feedStreamPat(rawSid) =>
              ResourceId.parse(rawSid) match
                case None => false
                case Some(subId) =>
                  postFields.get("t").foreach: t =>
                    if t.trim.nonEmpty then
                      Using.resource(ds.getConnection): c =>
                        val _ = JdbcFeedSubscriptionRepository.updateModify(
                          c,
                          userId,
                          subId,
                          title = Some(t.trim),
                          categoryId = None,
                          position = None,
                          filter = None
                        )
                        ()
                  val addLab = postFields.get("a").flatMap(parseLabelStream)
                  val remLab = postFields.get("r").flatMap(parseLabelStream)
                  (addLab, remLab) match
                    case (None, None) =>
                      press.backend.cache.PressCache.current.invalidateCategoryTree(userId)
                      UiUpdateNotifier.publishTree(userId, "greader.subscriptionEdit")
                      log.debug("greaderSubscriptionEdit userId={} action=edit subscriptionId={}", userId.toString, subId.toString)
                      true
                    case _ =>
                      Using.resource(ds.getConnection): c =>
                        JdbcFeedSubscriptionRepository.findByIdForUser(c, userId, subId) match
                          case None => false
                          case Some(row) =>
                            var catOpt: Option[UUID] = row.categoryId
                            remLab.foreach: oldNm =>
                              if row.categoryId
                                .flatMap(JdbcFeedCategoryRepository.findByIdForUser(c, userId, _).map(_.name))
                                .contains(oldNm)
                              then catOpt = None
                            addLab.foreach: nm =>
                              if nm == UncategorizedFolderStreamName then catOpt = None
                              else
                                JdbcFeedCategoryRepository.findByUserAndName(c, userId, nm) match
                                  case Some(cat) => catOpt = Some(cat.id)
                                  case None =>
                                    val nid = JdbcFeedCategoryRepository.insert(c, userId, nm, None)
                                    catOpt = Some(nid)
                            val ok = JdbcFeedSubscriptionRepository.updateModify(
                              c,
                              userId,
                              subId,
                              title = None,
                              categoryId = Some(catOpt),
                              position = None,
                              filter = None
                            )
                            if ok then
                              press.backend.cache.PressCache.current.invalidateCategoryTree(userId)
                              UiUpdateNotifier.publishTreeAndEntries(userId, "greader.subscriptionEdit")
                              log.debug("greaderSubscriptionEdit userId={} action=edit subscriptionId={}", userId.toString, subId.toString)
                            ok
            case _ => false
        case _ => false

  def renameTag(ds: DataSource, userId: UUID, postFields: Map[String, String]): Boolean =
    val s = postFields.getOrElse("s", "")
    val dest = postFields.getOrElse("dest", "")
    (parseLabelStream(s), parseLabelStream(dest)) match
      case (Some(oldN), Some(newN))
          if oldN != newN && oldN != UncategorizedFolderStreamName && newN != UncategorizedFolderStreamName =>
        Using.resource(ds.getConnection): c =>
          JdbcFeedCategoryRepository.findByUserAndName(c, userId, oldN) match
            case None => false
            case Some(row) =>
              val ok = JdbcFeedCategoryRepository.update(
                c,
                userId,
                row.id,
                name = Some(newN),
                parentId = None,
                position = None
              )
              if ok then
                press.backend.cache.PressCache.current.invalidateCategoryTree(userId)
                UiUpdateNotifier.publishTree(userId, "greader.renameTag")
              ok
      case _ => false

  def disableTag(ds: DataSource, userId: UUID, folderStream: String): Boolean =
    parseLabelStream(folderStream) match
      case None => false
      case Some(nm) if nm == UncategorizedFolderStreamName => false
      case Some(nm) =>
        Using.resource(ds.getConnection): c =>
          JdbcFeedCategoryRepository.findByUserAndName(c, userId, nm) match
            case None => false
            case Some(row) =>
              val ok = JdbcFeedCategoryRepository.delete(c, userId, row.id)
              if ok then
                press.backend.cache.PressCache.current.invalidateCategoryTree(userId)
                UiUpdateNotifier.publishTreeAndEntries(userId, "greader.disableTag")
              ok


  def importOpml(ds: DataSource, userId: UUID, bytes: Array[Byte]): Boolean =
    authUser(ds, userId) match
      case None => false
      case Some(auth) =>
        val ok = OpmlService.importOpml(ds, auth, bytes).isRight
        if ok then UiUpdateNotifier.publishTreeAndEntries(userId, "greader.importOpml")
        ok
