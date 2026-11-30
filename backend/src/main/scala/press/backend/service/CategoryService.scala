package press.backend.service

import press.backend.api.AuthUser
import press.backend.api.dto.*
import press.backend.repository.jdbc.JdbcFeedCategoryRepository
import press.backend.repository.jdbc.JdbcFeedCategoryRepository.CategoryRow
import press.backend.repository.jdbc.JdbcFeedEntryRepository
import press.backend.repository.jdbc.JdbcFeedEntryRepository.EntryScope
import press.backend.feed.RssXmlBuilder
import press.backend.repository.jdbc.JdbcFeedSubscriptionRepository
import press.backend.repository.jdbc.JdbcUserSettingsRepository
import press.backend.realtime.UiUpdateNotifier
import java.sql.Connection
import javax.sql.DataSource
import scala.util.Using

object CategoryService:
  private val MaxLimit = 1000

  private def resolvedTreeRootLabel(c: Connection, userId: Long): String =
    press.backend.cache.PressCache.current.userSettings.get(userId) match
      case Some(s) =>
        s.treeRootLabel.map(_.trim).filter(_.nonEmpty).getOrElse("Press")
      case None =>
        val sOpt = JdbcUserSettingsRepository.load(c, userId)
        sOpt.foreach(s => press.backend.cache.PressCache.current.userSettings.put(userId, s))
        sOpt
          .flatMap(_.treeRootLabel)
          .map(_.trim)
          .filter(_.nonEmpty)
          .getOrElse("Press")

  private def cachedCategories(c: Connection, userId: Long): List[CategoryRow] =
    press.backend.cache.PressCache.current.categoryTree.get(userId) match
      case Some(cs) => cs
      case None =>
        val cs = JdbcFeedCategoryRepository.listByUser(c, userId)
        press.backend.cache.PressCache.current.categoryTree.put(userId, cs)
        cs

  private def cachedUnreadCounts(c: Connection, userId: Long, subIds: Seq[Long]): Map[Long, Int] =
    press.backend.cache.PressCache.current
      .unreadStatsForSubscriptions(userId, subIds)(missing =>
        JdbcFeedSubscriptionRepository.unreadStatsBySubscriptions(c, userId, Some(missing))
      )
      .map { case (k, v) => k -> v._1 }

  def getTree(ds: DataSource, auth: AuthUser): Category =
    Using.resource(ds.getConnection): c =>
      val rootLabel = resolvedTreeRootLabel(c, auth.userId)
      val cats = cachedCategories(c, auth.userId)
      val subs = JdbcFeedSubscriptionRepository.listByUser(c, auth.userId)
      val unread = cachedUnreadCounts(c, auth.userId, subs.map(_.id))
      val catById = cats.map(x => x.id -> x).toMap
      def parentName(pid: Option[Long]): Option[String] =
        pid.flatMap(catById.get).map(_.name)
      def toSubscriptionDto(s: JdbcFeedSubscriptionRepository.SubscriptionRow): Subscription =
        Subscription(
          id = Some(s.id),
          name = Some(s.title),
          feedUrl = Some(s.rssUrl),
          message = s.feedMessage,
          errorCount = Some(s.errorCount),
          lastRefresh = FeedService.effectiveLastRefreshTs(s.feedId, s.lastRefresh).map(JdbcFeedSubscriptionRepository.tsIso),
          lastForceRefresh = s.lastForceRefresh.map(JdbcFeedSubscriptionRepository.tsIso),
          unread = Some(unread.getOrElse(s.id, 0)),
          categoryId = s.categoryId.map(_.toString),
          position = Some(s.position),
          filter = s.filter
        )
      def buildNode(row: CategoryRow): Category =
        val childRows = cats.filter(_.parentId.contains(row.id)).sortBy(r => (r.position, r.id))
        val childCats = childRows.map(buildNode)
        val feedsHere = subs
          .filter(_.categoryId.contains(row.id))
          .sortBy(s => (s.position, s.id))
          .map(toSubscriptionDto)
        Category(
          id = row.id.toString,
          name = row.name,
          expanded = !row.collapsed,
          position = Some(row.position),
          parentId = row.parentId.map(_.toString),
          parentName = parentName(row.parentId),
          children = childCats,
          feeds = feedsHere
        )
      val roots = cats.filter(_.parentId.isEmpty).sortBy(r => (r.position, r.id))
      val rootChildren = roots.map(buildNode)
      val rootFeeds = subs.filter(_.categoryId.isEmpty).sortBy(s => (s.position, s.id)).map(toSubscriptionDto)
      Category(
        id = "all",
        name = rootLabel,
        expanded = true,
        position = None,
        parentId = None,
        parentName = None,
        children = rootChildren,
        feeds = rootFeeds
      )

  def unreadCounts(ds: DataSource, auth: AuthUser): List[UnreadCount] =
    Using.resource(ds.getConnection): c =>
      val subs = JdbcFeedSubscriptionRepository.listByUser(c, auth.userId)
      val unread = cachedUnreadCounts(c, auth.userId, subs.map(_.id))
      val cats = cachedCategories(c, auth.userId)
      def unreadSumForCategoryFolder(catId: Long): Int =
        val sids = JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, catId)
        subs.filter(s => s.categoryId.exists(sids.contains)).map(s => unread.getOrElse(s.id, 0)).sum
      val subCounts = subs.map(s => UnreadCount(s.id, unread.getOrElse(s.id, 0)))
      val catCounts = cats.map(cat => UnreadCount(cat.id, unreadSumForCategoryFolder(cat.id)))
      (subCounts ++ catCounts).sortBy(_.id)

  def entries(
      ds: DataSource,
      auth: AuthUser,
      idParam: Option[String],
      readType: Option[String],
      newerThan: Option[Long],
      offset: Int,
      limit: Int,
      order: Option[String],
      keywords: Option[String],
      excludedSubscriptionIds: Option[String],
      tag: Option[String],
      includeContent: Boolean
  ): Either[ApiError, Entries] =
    val id = idParam.getOrElse("all").trim
    val rt = readType.getOrElse("ALL").trim
    val ord = order.getOrElse("DESC").trim
    val lim = limit.min(MaxLimit).max(0)
    val off = offset.max(0)
    val excl = parseExcludedLongList(excludedSubscriptionIds)
    Using.resource(ds.getConnection): c =>
      val scope = resolveEntryScope(c, auth.userId, id)
      scope match
        case Left(err) => Left(err)
        case Right(sc) =>
          val (rows, hasMore) = JdbcFeedEntryRepository.listEntries(
            c,
            auth.userId,
            sc,
            rt,
            newerThan,
            off,
            lim + 1,
            ord,
            keywords,
            excl,
            tag,
            includeContent
          )
          val ignored =
            sc == EntryScope.Starred || keywords.exists(_.trim.nonEmpty) || tag.exists(_.trim.nonEmpty)
          Right(
            Entries(
              name = None,
              feedLink = None,
              message = None,
              errorCount = None,
              offset = off,
              limit = lim,
              hasMore = hasMore,
              timestamp = System.currentTimeMillis,
              ignoredReadStatus = ignored,
              entries = rows
            )
          )

  def entriesAsRssXml(
      ds: DataSource,
      auth: AuthUser,
      idParam: Option[String],
      readType: Option[String],
      newerThan: Option[Long],
      offset: Int,
      limit: Int,
      order: Option[String],
      keywords: Option[String],
      excludedSubscriptionIds: Option[String],
      tag: Option[String]
  ): Either[ApiError, String] =
    val id = idParam.getOrElse("all").trim
    val rt = readType.getOrElse("ALL").trim
    val ord = order.getOrElse("DESC").trim
    val lim = limit.min(MaxLimit).max(1)
    val off = offset.max(0)
    val excl = parseExcludedLongList(excludedSubscriptionIds)
    Using.resource(ds.getConnection): c =>
      resolveEntryScope(c, auth.userId, id) match
        case Left(err) => Left(err)
        case Right(sc) =>
          val (rows, _) = JdbcFeedEntryRepository.listEntries(
            c,
            auth.userId,
            sc,
            rt,
            newerThan,
            off,
            lim + 1,
            ord,
            keywords,
            excl,
            tag,
            includeContent = true
          )
          val chTitle =
            id match
              case "all" => s"${resolvedTreeRootLabel(c, auth.userId)} articles"
              case "starred" => "Starred"
              case s =>
                s.toLongOption match
                  case Some(cid) =>
                    JdbcFeedCategoryRepository
                      .findByIdForUser(c, auth.userId, cid)
                      .map(_.name)
                      .getOrElse("Articles")
                  case None => "Articles"
          Right(RssXmlBuilder.build(chTitle, None, rows))

  def mark(ds: DataSource, auth: AuthUser, req: MarkRequest): Either[ApiError, Unit] =
    val read = req.read.getOrElse(true)
    Using.resource(ds.getConnection): c =>
      val scope = resolveMarkScope(c, auth.userId, req.id.trim)
      scope match
        case Left(err) => Left(err)
        case Right(sc) =>
          val excl = req.excludedSubscriptions.filter(_.nonEmpty)
          JdbcFeedEntryRepository.markScope(
            c,
            auth.userId,
            sc,
            read,
            req.olderThan,
            req.insertedBefore,
            req.keywords,
            excl
          )
          sc match
            case EntryScope.Category(subIds) =>
              val excludedSet = excl.map(_.toSet).getOrElse(Set.empty)
              val affected = subIds.filterNot(excludedSet.contains).map(sid => auth.userId -> sid)
              press.backend.cache.PressCache.current.invalidateUnreadStatsForSubscriptions(affected)
            case _ =>
              press.backend.cache.PressCache.current.invalidateUnreadStats(auth.userId)
          UiUpdateNotifier.publishTreeAndEntries(auth.userId, "category.mark")
          Right(())

  def addCategory(ds: DataSource, auth: AuthUser, body: AddCategoryRequest): Either[ApiError, Long] =
    if body.name.trim.isEmpty then Left(ApiError("name is required", Some("VALIDATION")))
    else
      parseParentRef(body.parentId) match
        case Left(e) => Left(e)
        case Right(pOpt) =>
          Using.resource(ds.getConnection): c =>
            val parentOk = pOpt.forall: pid =>
              JdbcFeedCategoryRepository.findByIdForUser(c, auth.userId, pid).isDefined
            if !parentOk then Left(ApiError("parent category not found", Some("NOT_FOUND")))
            else
              val id = JdbcFeedCategoryRepository.insert(c, auth.userId, body.name.trim, pOpt)
              press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
              UiUpdateNotifier.publishTree(auth.userId, "category.add")
              Right(id)

  def deleteCategory(ds: DataSource, auth: AuthUser, id: Long): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      if JdbcFeedCategoryRepository.delete(c, auth.userId, id) then
        press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
        UiUpdateNotifier.publishTreeAndEntries(auth.userId, "category.delete")
        Right(())
      else Left(ApiError("category not found", Some("NOT_FOUND")))

  def modifyCategory(ds: DataSource, auth: AuthUser, body: CategoryModificationRequest): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      if JdbcFeedCategoryRepository.findByIdForUser(c, auth.userId, body.id).isEmpty then
        Left(ApiError("category not found", Some("NOT_FOUND")))
      else
        val parentFieldOrErr: Either[ApiError, Option[Option[Long]]] = body.parentId match
          case None => Right(None)
          case Some(raw) =>
            parseParentRef(Some(raw)) match
              case Left(e) => Left(e)
              case Right(None) => Right(Some(None))
              case Right(Some(pid)) =>
                if pid == body.id then Left(ApiError("invalid parent", Some("BAD_REQUEST")))
                else if JdbcFeedCategoryRepository.findByIdForUser(c, auth.userId, pid).isEmpty then
                  Left(ApiError("parent category not found", Some("NOT_FOUND")))
                else if JdbcFeedCategoryRepository.isDescendantOf(c, auth.userId, body.id, pid) then
                  Left(
                    ApiError("cannot move category under its descendant", Some("BAD_REQUEST"))
                  )
                else Right(Some(Some(pid)))
        parentFieldOrErr match
          case Left(e) => Left(e)
          case Right(parentField) =>
            if !JdbcFeedCategoryRepository.update(
                c,
                auth.userId,
                body.id,
                body.name.map(_.trim).filter(_.nonEmpty),
                parentField,
                body.position
              )
            then Left(ApiError("category not found", Some("NOT_FOUND")))
            else
              press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
              UiUpdateNotifier.publishTreeAndEntries(auth.userId, "category.modify")
              Right(())

  def collapseCategory(ds: DataSource, auth: AuthUser, body: CollapseRequest): Either[ApiError, Unit] =
    Using.resource(ds.getConnection): c =>
      if JdbcFeedCategoryRepository.setCollapsed(c, auth.userId, body.id, body.collapse) then
        press.backend.cache.PressCache.current.invalidateCategoryTree(auth.userId)
        UiUpdateNotifier.publishTree(auth.userId, "category.collapse")
        Right(())
      else Left(ApiError("category not found", Some("NOT_FOUND")))

  private def parseParentRef(raw: Option[String]): Either[ApiError, Option[Long]] =
    raw match
      case None | Some("") | Some("all") => Right(None)
      case Some(s) =>
        s.toLongOption.toRight(ApiError("invalid parentId", Some("BAD_REQUEST"))).map(Some(_))

  private def parseExcludedLongList(raw: Option[String]): Option[List[Long]] =
    raw.map(_.split(',').toList.map(_.trim).filter(_.nonEmpty).flatMap(_.toLongOption)).filter(_.nonEmpty)

  private def resolveEntryScope(c: java.sql.Connection, userId: Long, id: String): Either[ApiError, EntryScope] =
    id match
      case "all" => Right(EntryScope.All)
      case "starred" => Right(EntryScope.Starred)
      case s =>
        s.toLongOption match
          case None => Left(ApiError("invalid category id", Some("BAD_REQUEST")))
          case Some(cid) =>
            val cats = cachedCategories(c, userId)
            if !cats.exists(_.id == cid) then
              Left(ApiError("category not found", Some("NOT_FOUND")))
            else
              val tree = JdbcFeedCategoryRepository.subtreeIdsInMemory(cats, cid)
              val subs = JdbcFeedSubscriptionRepository.listByUser(c, userId)
              val subIds = subs.filter(sub => sub.categoryId.exists(tree.contains)).map(_.id)
              Right(EntryScope.Category(subIds))

  private def resolveMarkScope(c: java.sql.Connection, userId: Long, id: String): Either[ApiError, EntryScope] =
    resolveEntryScope(c, userId, id)
