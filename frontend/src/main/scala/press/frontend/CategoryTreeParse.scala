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
