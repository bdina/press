package press.frontend.reader

import org.scalajs.dom
import scala.scalajs.js.URIUtils
import scala.util.Try
import ujson.*

final case class ReaderSettings(
    dwellSeconds: Int,
    previewMaxChars: Int,
    previewIncludeImages: Boolean
)

object ReaderEntryModel:
  def stripHtmlToText(raw: String): String =
    if raw.isEmpty then ""
    else
      val el = dom.document.createElement("div")
      el.innerHTML = raw
      Option(el.textContent).map(_.trim).getOrElse("")

  def truncateText(raw: String, maxChars: Int): String =
    if raw.length > maxChars then raw.take(maxChars) + "…"
    else raw

  def entryIdsFromEntriesJson(entriesJv: Option[Value]): Vector[String] =
    entriesJv
      .flatMap(_.obj.get("entries").collect { case a: Arr => a })
      .map(
        _.value.toVector.flatMap: ev =>
          ev.obj.get("id").flatMap:
            case Str(s) if s.nonEmpty => Some(s)
            case Num(n) => Some(n.toString)
            case _ => None
      )
      .getOrElse(Vector.empty)

  def hasMoreFromPageSize(pageEntryCount: Int, pageSize: Int): Boolean =
    pageEntryCount >= pageSize

  def unreadCountInEntriesJson(entriesJv: Option[Value]): Int =
    entriesJv
      .flatMap(_.obj.get("entries").collect { case a: Arr => a })
      .map(_.value.count(ev => !ev.obj.get("read").exists(_.bool)))
      .getOrElse(0)

  def entryLogicalKey(entryJson: Value): Option[(String, String)] =
    for
      fid <- entryJson.obj.get("feedId").collect { case Str(s) if s.nonEmpty => s }
      guid <- entryJson.obj.get("guid").collect { case Str(s) if s.nonEmpty => s }
    yield (fid, guid)

  def sameLogicalEntry(a: Value, b: Value): Boolean =
    val idA = entryIdString(a)
    val idB = entryIdString(b)
    if idA.nonEmpty && idA == idB then true
    else
      (entryLogicalKey(a), entryLogicalKey(b)) match
        case (Some(ka), Some(kb)) => ka == kb
        case _ => false

  def appendEntriesDedupById(existing: Option[Value], incomingPage: Value): Option[Value] =
    val existingRows =
      existing
        .flatMap(_.obj.get("entries").collect { case arr: Arr => arr.value.toVector })
        .getOrElse(Vector.empty)
    val incomingRows =
      incomingPage.obj.get("entries").collect { case arr: Arr => arr.value.toVector }.getOrElse(Vector.empty)
    val seenIds = scala.collection.mutable.HashSet.empty[String]
    val seenLogical = scala.collection.mutable.HashSet.empty[(String, String)]
    val merged =
      (existingRows ++ incomingRows).flatMap: row =>
        val id = entryIdString(row)
        val logical = entryLogicalKey(row)
        if id.isEmpty || seenIds.contains(id) || logical.exists(seenLogical.contains) then None
        else
          seenIds += id
          logical.foreach(seenLogical += _)
          Some(row)
    val cp = read(write(incomingPage))
    cp.obj.update("entries", Arr.from(merged))
    Some(cp)

  def reconcileSelection(
      selected: Set[String],
      anchor: Option[String],
      visibleIds: Vector[String]
  ): (Set[String], Option[String]) =
    val visibleSet = visibleIds.toSet
    val nextSelected = selected.intersect(visibleSet)
    val nextAnchor = anchor.filter(visibleSet.contains)
    (nextSelected, nextAnchor)

  def applyRangeSelection(
      visibleIds: Vector[String],
      selected: Set[String],
      anchor: Option[String],
      clickedId: String,
      shouldSelect: Boolean
  ): Set[String] =
    val clickIdx = visibleIds.indexOf(clickedId)
    val anchorIdx = anchor.flatMap(id => Option(visibleIds.indexOf(id)).filter(_ >= 0))
    if clickIdx < 0 || anchorIdx.isEmpty then selected
    else
      val from = math.min(clickIdx, anchorIdx.get)
      val to = math.max(clickIdx, anchorIdx.get)
      val rangeIds = visibleIds.slice(from, to + 1).toSet
      if shouldSelect then selected ++ rangeIds
      else selected -- rangeIds

  def buildMarkMultiplePayload(entryIds: Vector[String], readValue: Boolean): Value =
    Obj(
      "requests" -> Arr.from(
        entryIds.map(id => Obj("id" -> Str(id), "read" -> Bool(readValue)))
      )
    )

  def updateEntriesReadState(entriesJv: Option[Value], entryId: String, readValue: Boolean): Option[Value] =
    entriesJv.map: v =>
      val cp = read(write(v))
      cp.obj.get("entries") match
        case Some(arr: Arr) =>
          val updated = arr.value.map: ev =>
            val idMatches = ev.obj.get("id").exists:
              case Str(s) => s == entryId
              case Num(n) => n.toString == entryId
              case _ => false
            if idMatches then
              val evCopy = read(write(ev))
              evCopy.obj.update("read", Bool(readValue))
              evCopy
            else ev
          cp.obj.update("entries", Arr.from(updated))
          cp
        case _ => cp

  def entryIdString(entryJson: Value): String =
    entryJson.obj.get("id") match
      case Some(Str(s)) => s
      case Some(Num(n)) => n.toString
      case _ => ""

  def shouldKeepLocallyVisible(
      readType: String,
      focusedId: Option[String],
      selectedIds: Set[String],
      entryId: String
  ): Boolean =
    readType == "UNREAD" && (focusedId.contains(entryId) || selectedIds.contains(entryId))

  def spliceEntryByPublished(
      entriesJv: Option[Value],
      entryRow: Value,
      order: String
  ): Option[Value] =
    entriesJv.flatMap: v =>
      v.obj.get("entries") match
        case Some(arr: Arr) =>
          val rowId = entryIdString(entryRow)
          val items = arr.value.toVector
          if rowId.isEmpty || items.exists(sameLogicalEntry(_, entryRow)) then Some(v)
          else
            val rowPublished = entryRow.obj.get("published").collect { case Num(n) => n.toLong }
            val insertAt = rowPublished match
              case None => items.length
              case Some(p) =>
                val idx = items.indexWhere: ev =>
                  ev.obj.get("published").collect { case Num(n) => n.toLong } match
                    case Some(other) => if order == "ASC" then other > p else other < p
                    case None => false
                if idx < 0 then items.length else idx
            val updated = items.take(insertAt) ++ Vector(entryRow) ++ items.drop(insertAt)
            val cp = read(write(v))
            cp.obj.update("entries", Arr.from(updated))
            Some(cp)
        case _ => None

  def entryRowById(entriesJv: Option[Value], entryId: String): Option[Value] =
    entriesJv
      .flatMap(_.obj.get("entries").collect { case arr: Arr => arr.value })
      .flatMap(_.find(row => entryIdString(row) == entryId))

  def withReadState(entry: Value, readValue: Boolean): Value =
    val cp = read(write(entry))
    cp.obj.update("read", Bool(readValue))
    cp

  def promoteEntryId(
      entriesJv: Option[Value],
      oldId: String,
      canonicalEntry: Value
  ): Option[Value] =
    val canonicalId = entryIdString(canonicalEntry)
    if canonicalId.isEmpty then entriesJv
    else
      entriesJv.map: v =>
        val cp = read(write(v))
        cp.obj.get("entries") match
          case Some(arr: Arr) =>
            val seenIds = scala.collection.mutable.HashSet.empty[String]
            val seenLogical = scala.collection.mutable.HashSet.empty[(String, String)]
            val updated = arr.value.flatMap: ev =>
              val matches =
                entryIdString(ev) == oldId || sameLogicalEntry(ev, canonicalEntry)
              val nextRow =
                if matches then
                  val evCopy = read(write(ev))
                  evCopy.obj.update("id", Str(canonicalId))
                  canonicalEntry.obj.get("read").foreach(r => evCopy.obj.update("read", r))
                  canonicalEntry.obj.get("starred").foreach(s => evCopy.obj.update("starred", s))
                  evCopy
                else ev
              val nid = entryIdString(nextRow)
              val lkey = entryLogicalKey(nextRow)
              if nid.isEmpty || seenIds.contains(nid) || lkey.exists(seenLogical.contains) then None
              else
                seenIds += nid
                lkey.foreach(seenLogical += _)
                Some(nextRow)
            cp.obj.update("entries", Arr.from(updated))
            cp
          case _ => cp

  def reconcilePromotedId(
      focusedEntry: Option[String],
      selectedIds: Set[String],
      rangeAnchor: Option[String],
      oldId: String,
      canonicalId: String
  ): (Option[String], Set[String], Option[String]) =
    if canonicalId.isEmpty || oldId == canonicalId then (focusedEntry, selectedIds, rangeAnchor)
    else
      val nextFocused = focusedEntry.map(id => if id == oldId then canonicalId else id)
      val nextSelected =
        if selectedIds.contains(oldId) then (selectedIds - oldId) + canonicalId
        else selectedIds
      val nextAnchor = rangeAnchor.map(id => if id == oldId then canonicalId else id)
      (nextFocused, nextSelected, nextAnchor)

  def upsertRetainedReadRow(retained: Vector[Value], row: Value): Vector[Value] =
    val rowId = entryIdString(row)
    if rowId.isEmpty then retained
    else
      val marked = withReadState(row, readValue = true)
      val idx = retained.indexWhere(existing => sameLogicalEntry(existing, marked))
      if idx >= 0 then retained.updated(idx, marked)
      else retained :+ marked

  def removeRetainedRow(
      retained: Vector[Value],
      entryId: String,
      referenceRow: Option[Value] = None
  ): Vector[Value] =
    retained.filterNot: existing =>
      entryIdString(existing) == entryId || referenceRow.exists(sameLogicalEntry(existing, _))

  def promoteRetainedRow(
      retained: Vector[Value],
      oldId: String,
      canonicalEntry: Value
  ): Vector[Value] =
    val canonicalId = entryIdString(canonicalEntry)
    if canonicalId.isEmpty then retained
    else
      val canonicalRead = canonicalEntry.obj.get("read").exists(_.bool)
      val seenIds = scala.collection.mutable.HashSet.empty[String]
      val seenLogical = scala.collection.mutable.HashSet.empty[(String, String)]
      retained.flatMap: row =>
        val matches = entryIdString(row) == oldId || sameLogicalEntry(row, canonicalEntry)
        if matches && !canonicalRead then None
        else
          val nextRow =
            if matches then
              val copy = read(write(row))
              copy.obj.update("id", Str(canonicalId))
              copy.obj.update("read", Bool(true))
              canonicalEntry.obj.get("starred").foreach(s => copy.obj.update("starred", s))
              copy
            else row
          val nid = entryIdString(nextRow)
          val lkey = entryLogicalKey(nextRow)
          if nid.isEmpty || seenIds.contains(nid) || lkey.exists(seenLogical.contains) then None
          else
            seenIds += nid
            lkey.foreach(seenLogical += _)
            Some(nextRow)

  def ensureEntryReadState(
      entriesJv: Option[Value],
      entryId: String,
      referenceRow: Option[Value],
      readValue: Boolean,
      order: String
  ): Option[Value] =
    entriesJv.flatMap: v =>
      v.obj.get("entries") match
        case Some(arr: Arr) =>
          val items = arr.value.toVector
          val matchIdx = items.indexWhere: ev =>
            entryIdString(ev) == entryId || referenceRow.exists(sameLogicalEntry(ev, _))
          if matchIdx >= 0 then
            val cp = read(write(v))
            val updatedRow = withReadState(items(matchIdx), readValue)
            cp.obj.update("entries", Arr.from(items.updated(matchIdx, updatedRow)))
            Some(cp)
          else
            referenceRow
              .map(row => withReadState(row, readValue))
              .flatMap(row => spliceEntryByPublished(Some(v), row, order))
              .orElse(Some(v))
        case _ => Some(v)

  def entriesJsonWithRetainedReadRows(
      entriesJv: Option[Value],
      retainedReadRows: Vector[Value],
      readType: String,
      order: String
  ): Option[Value] =
    if readType != "UNREAD" || retainedReadRows.isEmpty then entriesJv
    else
      entriesJv match
        case None => None
        case Some(jv) =>
          retainedReadRows.foldLeft(Option(jv)): (accOpt, retainedRow) =>
            accOpt.flatMap: acc =>
              acc.obj.get("entries") match
                case Some(arr: Arr) =>
                  val items = arr.value.toVector
                  val matchIdx = items.indexWhere(ev => sameLogicalEntry(ev, retainedRow))
                  if matchIdx >= 0 then
                    val cp = read(write(acc))
                    val mergedRow = read(write(items(matchIdx)))
                    val rid = entryIdString(retainedRow)
                    if rid.nonEmpty then mergedRow.obj.update("id", Str(rid))
                    mergedRow.obj.update("read", Bool(true))
                    retainedRow.obj.get("starred").foreach(s => mergedRow.obj.update("starred", s))
                    cp.obj.update("entries", Arr.from(items.updated(matchIdx, mergedRow)))
                    Some(cp)
                  else spliceEntryByPublished(Some(acc), retainedRow, order)
                case _ => Some(acc)

  def entriesJsonWithPinnedUnreadRow(
      entriesJv: Option[Value],
      detailJv: Option[Value],
      focusedListingRow: Option[Value],
      focusedId: Option[String],
      readType: String,
      order: String
  ): Option[Value] =
    (focusedId, detailJv, readType) match
      case (Some(fid), _, "UNREAD") =>
        val matchingListingRow = focusedListingRow.filter(row => entryIdString(row) == fid)
        val matchingDetail =
          detailJv.filter: detail =>
            entryIdString(detail) == fid || matchingListingRow.exists(sameLogicalEntry(detail, _))
        val entryToPin = matchingDetail.orElse(matchingListingRow)
        entriesJv match
          case Some(jv) =>
            val items = jv.obj.get("entries").collect { case a: Arr => a.value.toVector }.getOrElse(Vector.empty)
            val alreadyPresent =
              items.exists: ev =>
                entryIdString(ev) == fid || entryToPin.exists(sameLogicalEntry(ev, _))
            if alreadyPresent then entriesJv
            else entryToPin.flatMap(row => spliceEntryByPublished(Some(jv), row, order)).orElse(entriesJv)
          case None => None
      case _ => entriesJv

  def settingsFrom(v: Value): ReaderSettings =
    val o = v.obj
    val dwell = o.get("previewAutoReadDelaySeconds").collect { case Num(n) => n.toInt }.getOrElse(2).max(1)
    val maxChars = o.get("previewMaxChars").collect { case Num(n) => n.toInt }.getOrElse(2000).max(100)
    val includeImages = o.get("previewIncludeImages").collect { case Bool(b) => b }.getOrElse(true)
    ReaderSettings(dwell, maxChars, includeImages)

  def subscriptionFaviconUrl(feedUrl: String): Option[String] =
    Try:
      val u = new dom.URL(feedUrl)
      val host = u.hostname
      if host.isEmpty then throw new IllegalArgumentException("empty host")
      val enc = URIUtils.encodeURIComponent(host)
      s"https://www.google.com/s2/favicons?domain=$enc&sz=32"
    .toOption.filter(_.nonEmpty)
