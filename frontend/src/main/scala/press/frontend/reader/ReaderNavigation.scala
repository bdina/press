package press.frontend.reader

import ujson.*

enum ReaderShortcutAction:
  case NextEntry, PrevEntry, ToggleRead, Star, OpenOriginal, MarkAllRead, ToggleSubscriptionSidebar,
    ShowShortcutsHelp, None

object ReaderNavigation:

  def entryIdFromObject(eo: Obj): Option[String] =
    eo.value.get("id") flatMap:
      case Str(s) if s.nonEmpty => Some(s)
      case Num(n) => Some(n.toString)
      case _ => None

  def entryIdsFromEntriesJson(entriesRoot: Value): List[String] =
    entriesRoot.obj.get("entries") match
      case Some(a: Arr) =>
        a.value.toList.flatMap(ev => entryIdFromObject(ev.obj))
      case _ => Nil

  def nextEntryId(orderedIds: List[String], current: Option[String]): Option[String] =
    current match
      case None => orderedIds.headOption
      case Some(id) =>
        val idx = orderedIds.indexOf(id)
        if idx < 0 then orderedIds.headOption
        else if idx + 1 < orderedIds.length then Some(orderedIds(idx + 1))
        else None

  def prevEntryId(orderedIds: List[String], current: Option[String]): Option[String] =
    current match
      case None => None
      case Some(id) =>
        val idx = orderedIds.indexOf(id)
        if idx <= 0 then None
        else Some(orderedIds(idx - 1))
