package press.backend.greader

import press.backend.api.AuthUser
import press.backend.api.dto.SubscribeRequest
import press.backend.repository.jdbc.JdbcFeedCategoryRepository
import press.backend.repository.jdbc.JdbcFeedEntryRepository
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository
import press.backend.repository.jdbc.JdbcUserRepository
import press.backend.security.Passwords
import press.backend.service.FeedService
import press.backend.service.OpmlService
import spray.json.*

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import javax.sql.DataSource
import scala.util.Using
import scala.util.matching.Regex

object GReaderService:
  val ReadingListStream: String = "user/-/state/com.google/reading-list"
  val StarredStream: String = "user/-/state/com.google/starred"
  val ReadStateStream: String = "user/-/state/com.google/read"

  private val feedStreamPat: Regex = """^feed/(\d+)$""".r
  private val itemTagPat: Regex = """tag:google\.com,2005:reader/item/([0-9a-fA-F]+)""".r

  def clientLogin(ds: DataSource, sessions: GReaderSessionStore, email: String, passwd: String): String =
    val user = email.trim
    val p = passwd
    if user.isEmpty || p.isEmpty then "Error=BadRequest\n"
    else
      Using.resource(ds.getConnection): c =>
        JdbcUserRepository.findGReaderCredentials(c, user) match
          case None => "Error=BadRequest\n"
          case Some(gc) =>
            if gc.disabled then "Error=BadRequest\n"
            else if !Passwords.verify(p, gc.readerPasswordHash, gc.readerSalt) then "Error=BadRequest\n"
            else
              val authKey = sessions.createSession(gc.id, gc.name)
              val sid = authKey
              s"SID=$sid\nAuth=$authKey\n"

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

  def authUser(ds: DataSource, userId: Long): Option[AuthUser] =
    Using.resource(ds.getConnection): c =>
      JdbcUserRepository.findById(c, userId).map: u =>
        AuthUser(u.id, u.name, JdbcUserRepository.isAdmin(c, u.id), u.passwordChangeRequired)

  def subscriptionListJson(ds: DataSource, userId: Long): String =
    Using.resource(ds.getConnection): c =>
      val subs = JdbcFeedSubscriptionRepository.listByUser(c, userId)
      val cats = JdbcFeedCategoryRepository.listByUser(c, userId).map(x => x.id -> x).toMap
      val arr = JsArray(subs.map: s =>
        val catJs: Vector[JsValue] = s.categoryId.flatMap(cats.get) match
          case None => Vector.empty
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
          "htmlUrl" -> JsString(feedLinkForFeed(c, s.feedId).getOrElse(s.rssUrl))
        )
      .toVector)
      JsObject("subscriptions" -> arr).compactPrint

  private def feedLinkForFeed(c: java.sql.Connection, feedId: Long): Option[String] =
    Using.resource(c.prepareStatement("SELECT link FROM feed WHERE id = ?")): st =>
      st.setLong(1, feedId)
      Using.resource(st.executeQuery()): rs =>
        if !rs.next() then None
        else Option(rs.getString(1)).filter(_.nonEmpty)

  def tagListJson(ds: DataSource, userId: Long): String =
    Using.resource(ds.getConnection): c =>
      val cats = JdbcFeedCategoryRepository.listByUser(c, userId)
      val arr = JsArray(
        cats.map: row =>
          JsObject(
            "id" -> JsString(labelStreamId(row.name)),
            "type" -> JsString("folder")
          )
        .toVector
      )
      JsObject("tags" -> arr).compactPrint

  private def restrictSubsForStream(
      c: java.sql.Connection,
      userId: Long,
      stream: String
  ): Either[String, Option[List[Long]]] =
    stream match
      case `ReadingListStream` => Right(None)
      case `StarredStream` => Right(None)
      case feedStreamPat(subId) =>
        val sid = subId.toLong
        if JdbcFeedSubscriptionRepository.findByIdForUser(c, userId, sid).isEmpty then
          Left("unknown stream")
        else Right(Some(List(sid)))
      case _ =>
        parseLabelStream(stream) match
          case None => Left("unknown stream")
          case Some(nm) =>
            JdbcFeedCategoryRepository.findByUserAndName(c, userId, nm) match
              case None => Right(Some(Nil))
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
      userId: Long,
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
              val excludeRead = xt.contains(ReadStateStream)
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
              val statusIds = page.map: row =>
                row.statusIdOpt.getOrElse(
                  JdbcFeedEntryRepository.ensureEntryStatusRow(
                    c,
                    userId,
                    row.subscriptionId,
                    row.entryId
                  )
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

  def streamItemsContentsJson(ds: DataSource, userId: Long, itemTagValues: List[String]): String =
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
    val hex = java.lang.Long.toHexString(r.statusId)
    val tagId = s"tag:google.com,2005:reader/item/$hex"
    val pubSec = r.published.map(_.toInstant.getEpochSecond.toDouble).getOrElse(0.0)
    val href = r.url.orElse(r.feedLink).getOrElse(r.rssUrl)
    val summary = r.content.getOrElse("")
    val catVec: Vector[JsValue] =
      Vector(JsString(ReadingListStream)) ++ r.categoryLabel.map(n => Vector(JsString(labelStreamId(n)))).getOrElse(Vector.empty)
    JsObject(
      "id" -> JsString(tagId),
      "title" -> JsString(r.title.getOrElse("")),
      "author" -> r.author.map(JsString(_)).getOrElse(JsNull),
      "published" -> JsNumber(pubSec),
      "crawlTimeMsec" -> JsString(System.currentTimeMillis.toString),
      "summary" -> JsObject("content" -> JsString(summary)),
      "alternate" -> JsArray(Vector(JsObject("href" -> JsString(href)))),
      "categories" -> JsArray(catVec),
      "origin" -> JsObject(
        "streamId" -> JsString(s"feed/${r.subscriptionId}"),
        "title" -> JsString(r.feedTitle)
      )
    )

  def editTag(ds: DataSource, userId: Long, itemTags: List[String], postFields: Map[String, String]): Boolean =
    val statusIds = itemTags.flatMap(parseItemHexToStatusId).distinct
    val markRead = postFields.get("a").contains(ReadStateStream)
    val markUnread = postFields.get("r").contains(ReadStateStream)
    val addStar = postFields.get("a").contains(StarredStream)
    val remStar = postFields.get("r").contains(StarredStream)
    if statusIds.isEmpty || (!markRead && !markUnread && !addStar && !remStar) then false
    else
      Using.resource(ds.getConnection): c =>
        var ok = false
        statusIds.foreach: sid =>
          if markRead && JdbcFeedEntryRepository.markEntryByStatusId(c, userId, sid, true) then ok = true
          if markUnread && JdbcFeedEntryRepository.markEntryByStatusId(c, userId, sid, false) then ok = true
          if addStar then
            markStarForStatus(c, userId, sid, starred = true)
            ok = true
          if remStar then
            markStarForStatus(c, userId, sid, starred = false)
            ok = true
        ok

  private def markStarForStatus(c: java.sql.Connection, userId: Long, statusId: Long, starred: Boolean): Unit =
    Using.resource(
      c.prepareStatement(
        """SELECT subscription_id FROM feed_entry_status WHERE user_id = ? AND id = ?"""
      )
    ): st =>
      st.setLong(1, userId)
      st.setLong(2, statusId)
      Using.resource(st.executeQuery()): rs =>
        if rs.next() then
          val subId = rs.getLong(1)
          val _ = JdbcFeedEntryRepository.setStarredByStatusId(c, userId, subId, statusId, starred)
          ()

  def quickAdd(ds: DataSource, userId: Long, quickaddUrl: String): String =
    val url = quickaddUrl.trim
    if url.isEmpty then """{"numResults":0,"error":"empty url"}"""
    else
      authUser(ds, userId) match
        case None => """{"numResults":0,"error":"user"}"""
        case Some(auth) =>
          FeedService.subscribe(ds, auth, SubscribeRequest(title = url, url = url, categoryId = None)) match
            case Left(e) =>
              JsObject("numResults" -> JsNumber(0), "error" -> JsString(e.error)).compactPrint
            case Right(subId) =>
              JsObject("numResults" -> JsNumber(1), "streamId" -> JsString(s"feed/$subId")).compactPrint

  def subscriptionEdit(
      ds: DataSource,
      userId: Long,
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
            case feedStreamPat(sid) =>
              FeedService.unsubscribe(ds, auth, sid.toLong).isRight
            case _ => false
        case "edit" =>
          s match
            case feedStreamPat(sid) =>
              val subId = sid.toLong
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
                case (None, None) => true
                case _ =>
                  Using.resource(ds.getConnection): c =>
                    JdbcFeedSubscriptionRepository.findByIdForUser(c, userId, subId) match
                      case None => false
                      case Some(row) =>
                        var catOpt: Option[Long] = row.categoryId
                        remLab.foreach: oldNm =>
                          if row.categoryId
                            .flatMap(JdbcFeedCategoryRepository.findByIdForUser(c, userId, _).map(_.name))
                            .contains(oldNm)
                          then catOpt = None
                        addLab.foreach: nm =>
                          JdbcFeedCategoryRepository.findByUserAndName(c, userId, nm) match
                            case Some(cat) => catOpt = Some(cat.id)
                            case None =>
                              val nid = JdbcFeedCategoryRepository.insert(c, userId, nm, None)
                              catOpt = Some(nid)
                        JdbcFeedSubscriptionRepository.updateModify(
                          c,
                          userId,
                          subId,
                          title = None,
                          categoryId = Some(catOpt),
                          position = None,
                          filter = None
                        )
            case _ => false
        case _ => false

  def renameTag(ds: DataSource, userId: Long, postFields: Map[String, String]): Boolean =
    val s = postFields.getOrElse("s", "")
    val dest = postFields.getOrElse("dest", "")
    (parseLabelStream(s), parseLabelStream(dest)) match
      case (Some(oldN), Some(newN)) if oldN != newN =>
        Using.resource(ds.getConnection): c =>
          JdbcFeedCategoryRepository.findByUserAndName(c, userId, oldN) match
            case None => false
            case Some(row) =>
              JdbcFeedCategoryRepository.update(
                c,
                userId,
                row.id,
                name = Some(newN),
                parentId = None,
                position = None
              )
      case _ => false

  def disableTag(ds: DataSource, userId: Long, folderStream: String): Boolean =
    parseLabelStream(folderStream) match
      case None => false
      case Some(nm) =>
        Using.resource(ds.getConnection): c =>
          JdbcFeedCategoryRepository.findByUserAndName(c, userId, nm) match
            case None => false
            case Some(row) => JdbcFeedCategoryRepository.delete(c, userId, row.id)


  def importOpml(ds: DataSource, userId: Long, bytes: Array[Byte]): Boolean =
    authUser(ds, userId) match
      case None => false
      case Some(auth) => OpmlService.importOpml(ds, auth, bytes).isRight
