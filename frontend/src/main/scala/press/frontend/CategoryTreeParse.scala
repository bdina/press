package press.frontend

import ujson.*

object CategoryTreeParse:
  final case class FeedRow(
      id: Long,
      title: String,
      feedUrl: String,
      unread: Int,
      categoryId: Option[String],
      filter: Option[String]
  )

  final case class SubscriptionPaneCategory(
      id: Long,
      name: String,
      serverExpanded: Boolean,
      displayExpanded: Boolean,
      feeds: List[FeedRow],
      children: List[SubscriptionPaneCategory]
  ):
    def subtreeUnread: Int =
      feeds.map(_.unread).sum + children.map(_.subtreeUnread).sum

  def subscriptionPaneLayout(v: Value, search: String): (List[FeedRow], List[SubscriptionPaneCategory]) =
    v match
      case o: Obj =>
        val q = search.trim.toLowerCase
        val forceExpand = q.nonEmpty
        val rootFeeds = filterFeedsForSearch(parseFeedsArray(o.obj.get("feeds")), q)
        val top =
          o.obj.get("children") match
            case Some(a: Arr) =>
              a.value.toList.flatMap(n => buildSubscriptionPaneCategory(n.obj, q, forceExpand))
            case _ => Nil
        (rootFeeds, top)
      case _ => (Nil, Nil)

  def feedsFromTree(v: Value): List[FeedRow] =
    v match
      case o: Obj => feedsUnderNode(o)
      case a: Arr => a.value.toList.flatMap(n => feedsUnderNode(n.obj))
      case _ => Nil

  def readerPairs(v: Value): List[(Long, String)] =
    feedsFromTree(v).map(r => (r.id, r.title))

  def categoryFolderOptions(v: Value): List[(String, String)] =
    v match
      case o: Obj =>
        o.obj.get("children") match
          case Some(a: Arr) =>
            ("", "Uncategorized") :: a.value.toList.flatMap(n => walkCategoryNode(n.obj, ""))
          case _ => List(("", "Uncategorized"))
      case _ => List(("", "Uncategorized"))

  def categorySubtreeIdSet(v: Value, rootCategoryId: String): Set[String] =
    if rootCategoryId.isEmpty then Set.empty
    else
      findCategoryNodeById(v, rootCategoryId) match
        case Some(o) => collectCategoryIdsUnder(o)
        case None => Set.empty

  def parentPickerOptions(v: Value, excludeIds: Set[String]): List[(String, String)] =
    categoryFolderOptions(v).filter((id, _) => id.isEmpty || !excludeIds.contains(id))

  def categoryParentIdForFolder(v: Value, folderId: String): String =
    findCategoryNodeById(v, folderId) match
      case Some(o) =>
        o.obj.get("parentId") match
          case Some(Str(s)) if s.nonEmpty => s
          case _ => ""
      case None => ""

  private def findCategoryNodeById(v: Value, id: String): Option[Obj] =
    def walk(o: Obj): Option[Obj] =
      nodeIdStr(o).filter(_ == id) match
        case Some(_) => Some(o)
        case None =>
          o.obj.get("children") match
            case Some(a: Arr) =>
              a.value.toList.view.collect { case c: Obj => c }.flatMap(walk).headOption
            case _ => None
    v match
      case o: Obj =>
        o.obj.get("children") match
          case Some(a: Arr) =>
            a.value.toList.view.collect { case c: Obj => c }.flatMap(walk).headOption
          case _ => None
      case _ => None

  private def collectCategoryIdsUnder(o: Obj): Set[String] =
    val self = nodeIdStr(o).toSet
    val below = o.obj.get("children") match
      case Some(a: Arr) =>
        a.value.toList.collect { case c: Obj => collectCategoryIdsUnder(c) }.foldLeft(Set.empty[String])(_ ++ _)
      case _ => Set.empty
    self ++ below

  private def nodeIdStr(o: Obj): Option[String] =
    o.obj.get("id") match
      case Some(Str(s)) if s.nonEmpty && s != "all" => Some(s)
      case _ => None

  private def walkCategoryNode(o: Obj, prefix: String): List[(String, String)] =
    val id = o.obj.get("id").collect { case Str(s) => s }.filter(s => s.nonEmpty && s != "all")
    val name = o.obj.get("name").collect { case Str(s) => s }.getOrElse("")
    val label = if prefix.isEmpty then name else s"$prefix / $name"
    val self = id.toList.map(i => (i, label))
    val kids = o.obj.get("children") match
      case Some(a: Arr) => a.value.toList.flatMap(n => walkCategoryNode(n.obj, label))
      case _ => Nil
    self ++ kids

  private def feedsUnderNode(o: Obj): List[FeedRow] =
    val here = parseFeedsArray(o.obj.get("feeds"))
    val kids = o.obj.get("children") match
      case Some(a: Arr) => a.value.toList.flatMap(n => feedsUnderNode(n.obj))
      case _ => Nil
    here ++ kids

  private def parseFeedsArray(opt: Option[Value]): List[FeedRow] =
    opt match
      case Some(a: Arr) =>
        a.value.toList.flatMap: f =>
          val fo = f.obj
          val idOpt = fo.obj.get("id").flatMap:
            case n: Num if n.num == n.num.toLong => Some(n.num.toLong)
            case _ => None
          idOpt.map: id =>
            val title = fo.obj.get("name").collect { case Str(s) => s }.filter(_.nonEmpty).getOrElse("Feed")
            val url = fo.obj.get("feedUrl").collect { case Str(s) => s }.getOrElse("")
            val unread = fo.obj.get("unread").collect { case Num(n) => n.toInt }.getOrElse(0)
            val cat = fo.obj.get("categoryId").collect { case Str(s) if s.nonEmpty => s }
            val filt = fo.obj.get("filter").collect { case Str(s) if s.nonEmpty => s }
            FeedRow(id, title, url, unread, cat, filt)
      case _ => Nil

  private def categoryIdLong(o: Obj): Option[Long] =
    o.obj.get("id") match
      case Some(Str(s)) if s.nonEmpty && s != "all" => s.toLongOption
      case Some(n: Num) if n.num == n.num.toLong => Some(n.num.toLong)
      case _ => None

  private def filterFeedsForSearch(rows: List[FeedRow], q: String): List[FeedRow] =
    if q.isEmpty then rows
    else
      rows.filter(r => r.title.toLowerCase.contains(q) || r.feedUrl.toLowerCase.contains(q))

  private def buildSubscriptionPaneCategory(
      o: Obj,
      q: String,
      forceExpand: Boolean
  ): Option[SubscriptionPaneCategory] =
    val idOpt = categoryIdLong(o)
    val name = o.obj.get("name").collect { case Str(s) => s }.getOrElse("")
    val serverExpanded = o.obj.get("expanded").collect { case Bool(b) => b }.getOrElse(true)
    val feedsHere = filterFeedsForSearch(parseFeedsArray(o.obj.get("feeds")), q)
    val childRows =
      o.obj.get("children") match
        case Some(a: Arr) => a.value.toList.flatMap(n => buildSubscriptionPaneCategory(n.obj, q, forceExpand))
        case _ => Nil
    if feedsHere.isEmpty && childRows.isEmpty then None
    else
      val displayExpanded = forceExpand || serverExpanded
      idOpt match
        case Some(id) =>
          Some(SubscriptionPaneCategory(id, name, serverExpanded, displayExpanded, feedsHere, childRows))
        case None => None
