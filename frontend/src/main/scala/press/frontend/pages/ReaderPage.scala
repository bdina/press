package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.ReactMouseEventFrom
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import press.frontend.ApiClient
import press.frontend.CategoryTreeParse
import press.frontend.Session
import press.frontend.components.IndeterminateRefreshProgress
import press.frontend.reader.ReaderKeyboard
import press.frontend.reader.ReaderNavigation
import press.frontend.reader.ReaderShortcutAction
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.URIUtils
import scala.util.Try
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class ReaderProps(onLogout: Callback, treeReloadIntervalMs: Long)

object ReaderPage:
  given Reusability[ReaderProps] = Reusability.always

  private[pages] final case class ReaderSettings(
      dwellSeconds: Int,
      previewMaxChars: Int,
      previewIncludeImages: Boolean
  )

  private final case class ReaderChrome(
      subscriptionCollapsed: Boolean,
      fullArticle: Boolean,
      showSiteIframe: Boolean,
      shortcutsHelpOpen: Boolean,
      viewportWidth: Int
  )

  private final case class EntrySelection(
      focusedEntry: Option[String],
      selectedIds: Set[String],
      rangeAnchor: Option[String]
  )

  private object ReaderSearchDebounce:
    var handle: Option[Int] = None
    def clear(): Unit =
      handle.foreach(dom.window.clearTimeout)
      handle = None

  private def creds: Option[(String, String)] = Session.load()

  private val entriesPageSize = 50

  private val subscriptionCollapsedStorageKey = "press.reader.subscriptionCollapsed"
  private val fullArticleStorageKey = "press.reader.fullArticle"

  private def entriesPath(
      sel: Option[Long],
      readType: String,
      order: String,
      offset: Int,
      limit: Int,
      keywordsTrimmed: String
  ): String =
    val rt = readType
    val ord = order
    val kwPart =
      val t = keywordsTrimmed.trim
      if t.isEmpty then ""
      else s"&keywords=${URIUtils.encodeURIComponent(t)}"
    sel match
      case None =>
        s"/rest/category/entries?id=all&readType=$rt&order=$ord&offset=$offset&limit=$limit&includeContent=false$kwPart"
      case Some(id) =>
        s"/rest/feed/entries?id=$id&readType=$rt&order=$ord&offset=$offset&limit=$limit&includeContent=false$kwPart"

  private[pages] def stripHtmlToText(raw: String): String =
    if raw.isEmpty then ""
    else
      val el = dom.document.createElement("div")
      el.innerHTML = raw
      Option(el.textContent).map(_.trim).getOrElse("")

  private[pages] def truncateText(raw: String, maxChars: Int): String =
    if raw.length > maxChars then raw.take(maxChars) + "…"
    else raw

  private def formatPublished(epochMillis: Option[Long]): String =
    epochMillis
      .flatMap(ms => Try(new js.Date(ms.toDouble).toLocaleString()).toOption)
      .getOrElse("Unknown date")

  private[pages] def entryIdsFromEntriesJson(entriesJv: Option[Value]): Vector[String] =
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

  private[pages] def hasMoreFromPageSize(pageEntryCount: Int, pageSize: Int): Boolean =
    pageEntryCount >= pageSize

  private[pages] def appendEntriesDedupById(existing: Option[Value], incomingPage: Value): Option[Value] =
    val existingRows =
      existing
        .flatMap(_.obj.get("entries").collect { case arr: Arr => arr.value.toVector })
        .getOrElse(Vector.empty)
    val incomingRows =
      incomingPage.obj.get("entries").collect { case arr: Arr => arr.value.toVector }.getOrElse(Vector.empty)
    val seen = scala.collection.mutable.HashSet.empty[String]
    val merged =
      (existingRows ++ incomingRows).flatMap: row =>
        val id = entryIdString(row)
        if id.isEmpty || seen.contains(id) then None
        else
          seen += id
          Some(row)
    val cp = read(write(incomingPage))
    cp.obj.update("entries", Arr.from(merged))
    Some(cp)

  private[pages] def reconcileSelection(
      selected: Set[String],
      anchor: Option[String],
      visibleIds: Vector[String]
  ): (Set[String], Option[String]) =
    val visibleSet = visibleIds.toSet
    val nextSelected = selected.intersect(visibleSet)
    val nextAnchor = anchor.filter(visibleSet.contains)
    (nextSelected, nextAnchor)

  private[pages] def applyRangeSelection(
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

  private[pages] def buildMarkMultiplePayload(entryIds: Vector[String], readValue: Boolean): Value =
    Obj(
      "requests" -> Arr.from(
        entryIds.map(id => Obj("id" -> Str(id), "read" -> Bool(readValue)))
      )
    )

  private[pages] def updateEntriesReadState(entriesJv: Option[Value], entryId: String, readValue: Boolean): Option[Value] =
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

  private[pages] def entryIdString(entryJson: Value): String =
    entryJson.obj.get("id") match
      case Some(Str(s)) => s
      case Some(Num(n)) => n.toString
      case _ => ""

  private[pages] def shouldKeepLocallyVisible(
      readType: String,
      focusedId: Option[String],
      selectedIds: Set[String],
      entryId: String
  ): Boolean =
    readType == "UNREAD" && (focusedId.contains(entryId) || selectedIds.contains(entryId))

  private[pages] def spliceEntryByPublished(
      entriesJv: Option[Value],
      entryRow: Value,
      order: String
  ): Option[Value] =
    entriesJv.flatMap: v =>
      v.obj.get("entries") match
        case Some(arr: Arr) =>
          val rowId = entryIdString(entryRow)
          val items = arr.value.toVector
          val existingIds = items.map(entryIdString)
          if rowId.isEmpty || existingIds.contains(rowId) then Some(v)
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

  private[pages] def entryRowById(entriesJv: Option[Value], entryId: String): Option[Value] =
    entriesJv
      .flatMap(_.obj.get("entries").collect { case arr: Arr => arr.value })
      .flatMap(_.find(row => entryIdString(row) == entryId))

  private[pages] def withReadState(entry: Value, readValue: Boolean): Value =
    val cp = read(write(entry))
    cp.obj.update("read", Bool(readValue))
    cp

  private[pages] def entriesJsonWithPinnedUnreadRow(
      entriesJv: Option[Value],
      detailJv: Option[Value],
      focusedListingRow: Option[Value],
      focusedId: Option[String],
      readType: String,
      order: String
  ): Option[Value] =
    (focusedId, detailJv, readType) match
      case (Some(fid), _, "UNREAD") =>
        val pinnedRow =
          detailJv
            .filter(detail => entryIdString(detail) == fid)
            .orElse(focusedListingRow.filter(row => entryIdString(row) == fid))
        val entryToPin = pinnedRow
        entriesJv match
          case Some(jv) =>
            val ids = entryIdsFromEntriesJson(Some(jv))
            if ids.contains(fid) then entriesJv
            else entryToPin.flatMap(row => spliceEntryByPublished(Some(jv), row, order)).orElse(entriesJv)
          case None => None
      case _ => entriesJv

  private[pages] def settingsFrom(v: Value): ReaderSettings =
    val o = v.obj
    val dwell = o.get("previewAutoReadDelaySeconds").collect { case Num(n) => n.toInt }.getOrElse(2).max(1)
    val maxChars = o.get("previewMaxChars").collect { case Num(n) => n.toInt }.getOrElse(2000).max(100)
    val includeImages = o.get("previewIncludeImages").collect { case Bool(b) => b }.getOrElse(true)
    ReaderSettings(dwell, maxChars, includeImages)

  private[pages] def subscriptionFaviconUrl(feedUrl: String): Option[String] =
    Try:
      val u = new dom.URL(feedUrl)
      val host = u.hostname
      if host.isEmpty then throw new IllegalArgumentException("empty host")
      val enc = URIUtils.encodeURIComponent(host)
      s"https://www.google.com/s2/favicons?domain=$enc&sz=32"
    .toOption.filter(_.nonEmpty)

  private def clearDwellTimer(h: Option[Int]): Unit =
    h.foreach(dom.window.clearTimeout)

  private val subscriptionPaneStorageKey = "press.reader.subscriptionPanePx"
  private val listingPaneStorageKey = "press.reader.listingPanePx"
  private val defaultSubscriptionPanePx = 240
  private val defaultListingPanePx = 460
  private val minSubscriptionPanePx = 180
  private val maxSubscriptionPanePx = 1600
  private val minListingPanePx = 280
  private val maxListingPanePx = 1600
  private val minPreviewPanePx = 320
  private val compactBreakpointPx = 980
  private val wideBreakpointPx = 1350

  private enum LayoutMode:
    case Compact
    case Medium
    case Wide

  private final case class PaneWidths(subscriptionPx: Int, listingPx: Int)

  private def clamp(value: Int, min: Int, max: Int): Int =
    math.max(min, math.min(max, value))

  private def layoutModeForWidth(viewportWidth: Int): LayoutMode =
    if viewportWidth >= wideBreakpointPx then LayoutMode.Wide
    else if viewportWidth >= compactBreakpointPx then LayoutMode.Medium
    else LayoutMode.Compact

  private[pages] def layoutModeNameForWidth(viewportWidth: Int): String =
    layoutModeForWidth(viewportWidth).toString

  private def minPreviewPanePxFor(layoutMode: LayoutMode): Int =
    layoutMode match
      case LayoutMode.Wide => minPreviewPanePx
      case LayoutMode.Medium => 280
      case LayoutMode.Compact => 0

  private def computePaneWidths(
      viewportWidth: Int,
      subscriptionPanePx: Int,
      listingPanePx: Int,
      subscriptionCollapsed: Boolean,
      layoutMode: LayoutMode
  ): PaneWidths =
    val compactMode = layoutMode == LayoutMode.Compact
    val effectiveSubscriptionCollapsed = subscriptionCollapsed || compactMode
    val subPx =
      if effectiveSubscriptionCollapsed then 0
      else
        val maxSubscriptionFromViewport =
          math.max(minSubscriptionPanePx, viewportWidth - listingPanePx - minPreviewPanePxFor(layoutMode) - 48)
        clamp(subscriptionPanePx, minSubscriptionPanePx, maxSubscriptionFromViewport)
    val listingPx =
      layoutMode match
        case LayoutMode.Compact => 0
        case LayoutMode.Medium =>
          val available = viewportWidth - subPx - 48
          val preferredFromViewport = (available * 0.45).toInt
          val preferred = math.min(listingPanePx, preferredFromViewport)
          val maxListingFromViewport =
            math.max(minListingPanePx, viewportWidth - subPx - minPreviewPanePxFor(layoutMode) - 48)
          clamp(preferred, minListingPanePx, maxListingFromViewport)
        case LayoutMode.Wide =>
          val maxListingFromViewport =
            math.max(minListingPanePx, viewportWidth - subPx - minPreviewPanePxFor(layoutMode) - 48)
          clamp(listingPanePx, minListingPanePx, maxListingFromViewport)
    PaneWidths(subPx, listingPx)

  private[pages] def effectivePaneWidthsFor(
      viewportWidth: Int,
      subscriptionPanePx: Int,
      listingPanePx: Int,
      subscriptionCollapsed: Boolean
  ): (Int, Int) =
    val mode = layoutModeForWidth(viewportWidth)
    val widths = computePaneWidths(viewportWidth, subscriptionPanePx, listingPanePx, subscriptionCollapsed, mode)
    (widths.subscriptionPx, widths.listingPx)

  private def readStoredInt(key: String): Option[Int] =
    Option(dom.window.localStorage)
      .flatMap(ls => Option(ls.getItem(key)))
      .flatMap(raw => Try(raw.toInt).toOption)

  private def withReadingMode(body: Value, mode: String): Value =
    val cp = read(write(body))
    cp.obj.update("readingMode", Str(mode))
    cp

  private object ReaderPageSync:
    @volatile var selFeed: Option[Long] = None
    @volatile var selEntry: Option[String] = None
    @volatile var readType: String = "UNREAD"
    @volatile var order: String = "DESC"
    @volatile var entriesLimit: Int = entriesPageSize
    @volatile var postKeywords: String = ""
    @volatile var subscriptionCollapsed: Boolean = false
    @volatile var focusedListingRow: Option[Value] = None
    @volatile var hasMoreEntries: Boolean = true
    @volatile var loadMoreInFlight: Boolean = false
    @volatile var pollHandle: Option[Int] = None
    def updateKeys(sf: Option[Long], se: Option[String], rt: String, o: String, lim: Int, kw: String, collapsed: Boolean): Unit =
      selFeed = sf
      selEntry = se
      readType = rt
      order = o
      entriesLimit = lim
      postKeywords = kw
      subscriptionCollapsed = collapsed
    def clearPoll(): Unit =
      pollHandle.foreach(dom.window.clearInterval)
      pollHandle = None

  private object ReaderRealtimeSync:
    @volatile var closeHandle: Option[ApiClient.EventSourceHandle] = None
    @volatile var reconnectHandle: Option[Int] = None
    @volatile var eventDebounceHandle: Option[Int] = None
    def clearReconnect(): Unit =
      reconnectHandle.foreach(dom.window.clearTimeout)
      reconnectHandle = None
    def clearDebounce(): Unit =
      eventDebounceHandle.foreach(dom.window.clearTimeout)
      eventDebounceHandle = None
    def closeEventSource(): Unit =
      closeHandle.foreach(_.close())
      closeHandle = None
    def clearAll(): Unit =
      closeEventSource()
      clearReconnect()
      clearDebounce()

  private[pages] def parseUiUpdateSignal(raw: String): Option[(Boolean, Boolean)] =
    Try(read(raw)).toOption.flatMap:
      case o: Obj =>
        val treeChanged = o.obj.get("treeChanged").exists(_.bool)
        val entriesChanged = o.obj.get("entriesChanged").exists(_.bool)
        val heartbeat = o.obj.get("heartbeat").exists(_.bool)
        if heartbeat then None else Some((treeChanged, entriesChanged))
      case _ => None

  private object ReaderPageKeyDispatch:
    @volatile var applyShortcut: ReaderShortcutAction => Unit = _ => ()

  val component =
    ScalaFn
      .withHooks[ReaderProps]
      .useState(Option.empty[Value])
      .useState(Option.empty[Long])
      .useState("UNREAD")
      .useState(Option.empty[Value])
      .useState(Option.empty[String])
      .useState(EntrySelection(None, Set.empty, None))
      .useState(Option.empty[Value])
      .useState(Option.empty[Int])
      .useState("DESC")
      .useState("")
      .useState("")
      .useState(ReaderSettings(3, 2000, true))
      .useState(defaultSubscriptionPanePx)
      .useState(defaultListingPanePx)
      .useState(false)
      .useState(false)
      .useState(Option.empty[Value])
      .useState(entriesPageSize)
      .useState("")
      .useState(ReaderChrome(false, false, false, false, dom.window.innerWidth.toInt))
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                case Success(Right(sv)) =>
                  ctx.hook17.setState.value(Some(sv)).runNow()
                  sv.obj.get("readingMode") match
                    case Some(Str(rm)) if rm == "UNREAD" || rm == "ALL" || rm == "READ" =>
                      ctx.hook3.setState.value(rm).runNow()
                    case _ => ()
                  ctx.hook12.setState.value(settingsFrom(sv)).runNow()
                case Success(Left(msg)) if ApiClient.isHttpUnauthorized(msg) =>
                  ctx.props.onLogout.runNow()
                case _ => ()
              ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(Some(v)).runNow()
                case Success(Left(msg)) =>
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                  else ctx.hook5.setState.value(Some(msg)).runNow()
                case Failure(_) => ()
        }
      }
      .useEffectOnMountBy { ctx =>
        Callback {
          readStoredInt(subscriptionPaneStorageKey)
            .map(v => clamp(v, minSubscriptionPanePx, maxSubscriptionPanePx))
            .foreach(v => ctx.hook13.setState.value(v).runNow())
          readStoredInt(listingPaneStorageKey)
            .map(v => clamp(v, minListingPanePx, maxListingPanePx))
            .foreach(v => ctx.hook14.setState.value(v).runNow())
          Option(dom.window.localStorage).foreach: ls =>
            val collapsed =
              Option(ls.getItem(subscriptionCollapsedStorageKey)).exists(r =>
                r == "1" || r.equalsIgnoreCase("true")
              )
            val full =
              Option(ls.getItem(fullArticleStorageKey)).exists(r => r == "1" || r.equalsIgnoreCase("true"))
            ctx.hook20
              .setState
              .value(ReaderChrome(collapsed, full, false, false, dom.window.innerWidth.toInt))
              .runNow()
        }
      }
      .useEffectOnMountBy { _ =>
        Callback {
          val fn: js.Function1[dom.KeyboardEvent, Unit] = (e: dom.KeyboardEvent) =>
            ReaderKeyboard.shortcutFromKeyboardEvent(e) match
              case ReaderShortcutAction.None => ()
              case action =>
                e.preventDefault()
                ReaderPageKeyDispatch.applyShortcut(action)
          dom.document.addEventListener("keydown", fn)
        }
      }
      .useEffectOnMountBy { ctx =>
        Callback {
          val onResize: js.Function1[dom.Event, Unit] =
            (_: dom.Event) =>
              val c = ctx.hook20.value
              ctx.hook20.setState.value(c.copy(viewportWidth = dom.window.innerWidth.toInt)).runNow()
          dom.window.addEventListener("resize", onResize)
          dom.window.addEventListener("orientationchange", onResize)
        }
      }
      .useEffectWithDepsBy(ctx => ctx.hook11.value) { ctx => rawSearch =>
        Callback {
          ReaderSearchDebounce.clear()
          val tid =
            dom.window.setTimeout(
              () => {
                ctx.hook19.setState.value(rawSearch.trim).runNow()
                ReaderSearchDebounce.handle = None
              },
              300.0
            )
          ReaderSearchDebounce.handle = Some(tid)
        }
      }
      .useEffectOnMountBy { ctx =>
        Callback {
          val intervalMs = ctx.props.treeReloadIntervalMs
          val onLogoutCb = ctx.props.onLogout
          def runSync(): Unit =
            Session.load() match
              case None => ()
              case Some(c) =>
                def onErr(msg: String): Unit =
                  if ApiClient.isHttpUnauthorized(msg) then onLogoutCb.runNow()
                  else ctx.hook5.setState.value(Some(msg)).runNow()
                ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                  case Success(Right(v)) => ctx.hook1.setState.value(Some(v)).runNow()
                  case Success(Left(msg)) => onErr(msg)
                  case Failure(_) => ()
                val path = entriesPath(
                  ReaderPageSync.selFeed,
                  ReaderPageSync.readType,
                  ReaderPageSync.order,
                  0,
                  ReaderPageSync.entriesLimit,
                  ReaderPageSync.postKeywords
                )
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) => ctx.hook4.setState(Some(v)).runNow()
                  case Success(Left(msg)) => onErr(msg)
                  case Failure(_) => ()
                ReaderPageSync.selEntry.foreach: eid =>
                  val enc = URIUtils.encodeURIComponent(eid)
                  ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                    case Success(Right(v)) => ctx.hook7.setState(Some(v)).runNow()
                    case Success(Left(msg)) => onErr(msg)
                    case Failure(_) => ()
          def runSyncDebounced(): Unit =
            ReaderRealtimeSync.clearDebounce()
            val h =
              dom.window.setTimeout(
                () =>
                  if dom.document.visibilityState == "visible" then runSync()
                ,
                220.0
              )
            ReaderRealtimeSync.eventDebounceHandle = Some(h)
          def connectSse(): Unit =
            Session.load() match
              case None => ()
              case Some(c) =>
                ApiClient.issueUiEventsToken(Some(c)).onComplete:
                  case Success(Right(token)) =>
                    ApiClient.openUiEvents(
                      token,
                      onMessage = raw =>
                        parseUiUpdateSignal(raw).foreach: (treeChanged, entriesChanged) =>
                          if treeChanged || entriesChanged then runSyncDebounced(),
                      onError = () =>
                        ReaderRealtimeSync.closeEventSource()
                        ReaderRealtimeSync.clearReconnect()
                        val rh = dom.window.setTimeout(() => connectSse(), 1200.0)
                        ReaderRealtimeSync.reconnectHandle = Some(rh)
                    ) match
                      case Left(_) =>
                        ReaderRealtimeSync.clearReconnect()
                        val rh = dom.window.setTimeout(() => connectSse(), 1200.0)
                        ReaderRealtimeSync.reconnectHandle = Some(rh)
                      case Right(handle) =>
                        ReaderRealtimeSync.closeHandle = Some(handle)
                  case Success(Left(_)) =>
                    ReaderRealtimeSync.clearReconnect()
                    val rh = dom.window.setTimeout(() => connectSse(), 1500.0)
                    ReaderRealtimeSync.reconnectHandle = Some(rh)
                  case Failure(_) =>
                    ReaderRealtimeSync.clearReconnect()
                    val rh = dom.window.setTimeout(() => connectSse(), 1500.0)
                    ReaderRealtimeSync.reconnectHandle = Some(rh)
          val visHandler: js.Function1[dom.Event, Unit] =
            (_: dom.Event) =>
              if dom.document.visibilityState == "visible" then runSync()
          dom.document.addEventListener("visibilitychange", visHandler)
          ReaderPageSync.clearPoll()
          ReaderRealtimeSync.clearAll()
          connectSse()
          if intervalMs > 0 then
            val h = dom.window.setInterval(
              () =>
                if dom.document.visibilityState == "visible" then runSync()
              ,
              intervalMs.toDouble
            )
            ReaderPageSync.pollHandle = Some(h)
        }
      }
      .useEffectWithDepsBy(ctx => (ctx.hook13.value, ctx.hook14.value)) { _ => dims =>
        Callback {
          Option(dom.window.localStorage).foreach: ls =>
            ls.setItem(subscriptionPaneStorageKey, dims._1.toString)
            ls.setItem(listingPaneStorageKey, dims._2.toString)
        }
      }
      .useEffectWithDepsBy(ctx => (ctx.hook2.value, ctx.hook3.value, ctx.hook9.value, ctx.hook19.value)) {
        ctx => key =>
          Callback {
            clearDwellTimer(ctx.hook8.value)
            ctx.hook8.setState.value(None).runNow()
            ReaderPageSync.focusedListingRow = None
            ctx.hook6.setState.value(EntrySelection(None, Set.empty, None)).runNow()
            ctx.hook7.setState.value(None).runNow()
            ctx.hook18.setState.value(entriesPageSize).runNow()
            ReaderPageSync.hasMoreEntries = true
            ReaderPageSync.loadMoreInFlight = false
            creds match
              case None => ()
              case Some(c) =>
                val path = entriesPath(key._1, key._2, key._3, 0, entriesPageSize, key._4.trim)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook4.setState(Some(v)).runNow()
                    val pageEntryCount = entryIdsFromEntriesJson(Some(v)).size
                    ctx.hook18.setState.value(pageEntryCount).runNow()
                    ReaderPageSync.hasMoreEntries = hasMoreFromPageSize(pageEntryCount, entriesPageSize)
                    ReaderPageSync.loadMoreInFlight = false
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                    else ctx.hook5.setState(Some(msg)).runNow()
                  case Failure(_) => ()
          }
      }
      .useEffectWithDepsBy(ctx => ctx.hook6.value.focusedEntry.getOrElse("")) { ctx => selKey =>
        Callback {
          clearDwellTimer(ctx.hook8.value)
          ctx.hook8.setState.value(None).runNow()
          val selOpt = Option.when(selKey.nonEmpty)(selKey)
          creds match
            case None => ()
            case Some(c) =>
              selOpt match
                case None =>
                  ctx.hook7.setState.value(None).runNow()
                case Some(eid) =>
                  val enc = URIUtils.encodeURIComponent(eid)
                  ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                    case Success(Right(v)) =>
                      ctx.hook7.setState(Some(v)).runNow()
                      val eo = v.obj
                      val read = eo.get("read").exists(_.bool)
                      if !read then
                        val dwellMs = ctx.hook12.value.dwellSeconds * 1000
                        val tid =
                          dom.window.setTimeout(
                            () => {
                              creds match
                                case None => ()
                                case Some(c2) =>
                                  if ctx.hook6.value.focusedEntry.contains(eid) then
                                    val mark = Obj("id" -> Str(eid), "read" -> true)
                                    ApiClient.postJson("/rest/entry/mark", mark, Some(c2)).onComplete:
                                      case Success(Right(_)) =>
                                        val keepLocal = shouldKeepLocallyVisible(
                                          ReaderPageSync.readType,
                                          ctx.hook6.value.focusedEntry,
                                          ctx.hook6.value.selectedIds,
                                          eid
                                        )
                                        ReaderPageSync.focusedListingRow =
                                          ReaderPageSync.focusedListingRow
                                            .filter(row => entryIdString(row) == eid)
                                            .map(row => withReadState(row, readValue = true))
                                        if keepLocal then
                                          updateEntriesReadState(ctx.hook4.value, eid, readValue = true).foreach(next =>
                                            ctx.hook4.setState.value(Some(next)).runNow()
                                          )
                                        else
                                          val path = entriesPath(
                                            ReaderPageSync.selFeed,
                                            ReaderPageSync.readType,
                                            ReaderPageSync.order,
                                            0,
                                            ReaderPageSync.entriesLimit,
                                            ReaderPageSync.postKeywords
                                          )
                                          ApiClient.getJson(path, Some(c2)).onComplete:
                                            case Success(Right(jv)) =>
                                              ctx.hook4.setState(Some(jv)).runNow()
                                            case _ => ()
                                        ApiClient.getJson("/rest/category/get", Some(c2)).onComplete:
                                          case Success(Right(jv)) =>
                                            ctx.hook1.setState.value(Some(jv)).runNow()
                                          case _ => ()
                                        val enc2 = URIUtils.encodeURIComponent(eid)
                                        ApiClient.getJson(s"/rest/entry/get?id=$enc2", Some(c2)).onComplete:
                                          case Success(Right(jv)) =>
                                            ctx.hook7.setState(Some(jv)).runNow()
                                          case _ => ()
                                      case Success(Left(msg)) =>
                                        if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                                        else ctx.hook5.setState.value(Some(msg)).runNow()
                                      case Failure(_) => ()
                            },
                            dwellMs
                          )
                        ctx.hook8.setState(Some(tid)).runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                      else ctx.hook5.setState(Some(msg)).runNow()
                    case Failure(_) => ()
        }
      }
      .useEffectWithDepsBy { ctx =>
        val merged = entriesJsonWithPinnedUnreadRow(
          ctx.hook4.value,
          ctx.hook7.value,
          ReaderPageSync.focusedListingRow,
          ctx.hook6.value.focusedEntry,
          ctx.hook3.value,
          ctx.hook9.value
        )
        entryIdsFromEntriesJson(merged).mkString("\u001f")
      } { ctx => _ =>
        Callback {
          val merged = entriesJsonWithPinnedUnreadRow(
            ctx.hook4.value,
            ctx.hook7.value,
            ReaderPageSync.focusedListingRow,
            ctx.hook6.value.focusedEntry,
            ctx.hook3.value,
            ctx.hook9.value
          )
          val visibleIds = entryIdsFromEntriesJson(merged)
          val focused = ctx.hook6.value.focusedEntry
          val readTy = ctx.hook3.value
          if readTy == "UNREAD" && focused.exists(f => !visibleIds.contains(f)) then
            ()
          else
            val (nextSelected, nextAnchor) =
              reconcileSelection(ctx.hook6.value.selectedIds, ctx.hook6.value.rangeAnchor, visibleIds)
            val nextFocused = focused.filter(visibleIds.contains)
            val nextState = EntrySelection(nextFocused, nextSelected, nextAnchor)
            if nextFocused.isEmpty then ReaderPageSync.focusedListingRow = None
            if nextState != ctx.hook6.value then
              ctx.hook6.setState.value(nextState).runNow()
        }
      }
      .render: ctx =>
        val props = ctx.props
        val treeJv = ctx.hook1.value
        val treeRootDisplayName =
          treeJv.flatMap(v => v.obj.get("name").collect { case Str(s) if s.nonEmpty => s }).getOrElse("Press")
        val selFeed = ctx.hook2.value
        val readType = ctx.hook3.value
        val entriesJv = ctx.hook4.value
        val err = ctx.hook5.value
        val selEntry = ctx.hook6.value.focusedEntry
        val entryJv = ctx.hook7.value
        val entriesForListing =
          entriesJsonWithPinnedUnreadRow(
            entriesJv,
            entryJv,
            ReaderPageSync.focusedListingRow,
            selEntry,
            readType,
            ctx.hook9.value
          )
        val selectedEntryIds = ctx.hook6.value.selectedIds
        val rangeAnchor = ctx.hook6.value.rangeAnchor
        val order = ctx.hook9.value
        val entriesLimit = ctx.hook18.value
        val postKeywordsDebounced = ctx.hook19.value
        val hasMoreEntries = ReaderPageSync.hasMoreEntries
        val loadingMoreEntries = ReaderPageSync.loadMoreInFlight
        val chrome = ctx.hook20.value
        val subscriptionCollapsed = chrome.subscriptionCollapsed
        val fullArticle = chrome.fullArticle
        val showSiteIframe = chrome.showSiteIframe
        val shortcutsHelpOpen = chrome.shortcutsHelpOpen
        ReaderPageSync.updateKeys(
          selFeed,
          selEntry,
          readType,
          order,
          entriesLimit,
          postKeywordsDebounced,
          subscriptionCollapsed
        )
        val subscriptionSearch = ctx.hook10.value
        val settings = ctx.hook12.value
        val subscriptionPanePx = ctx.hook13.value
        val listingPanePx = ctx.hook14.value
        val feedRefreshInProgress = ctx.hook15.value
        val refreshAllInProgress = ctx.hook16.value
        val viewportWidth = chrome.viewportWidth
        val layoutMode = layoutModeForWidth(viewportWidth)
        val effectiveCollapsed = subscriptionCollapsed || layoutMode == LayoutMode.Compact
        val paneWidths = computePaneWidths(
          viewportWidth,
          subscriptionPanePx,
          listingPanePx,
          subscriptionCollapsed,
          layoutMode
        )
        val effectiveSubscriptionPanePx = paneWidths.subscriptionPx
        val effectiveListingPanePx = paneWidths.listingPx
        val showListingResizer = layoutMode == LayoutMode.Wide
        def setSel(f: Option[Long]): Callback = ctx.hook2.setState.value(f)
        def setRead(t: String): Callback =
          ctx.hook3.setState.value(t) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                ctx.hook17.value match
                  case None => ()
                  case Some(body) =>
                    val payload = withReadingMode(body, t)
                    ApiClient.postJson("/rest/user/settings", payload, Some(c)).onComplete:
                      case Success(Right(_)) => ctx.hook17.setState.value(Some(payload)).runNow()
                      case Success(Left(msg)) =>
                        if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                        else ctx.hook5.setState.value(Some(msg)).runNow()
                      case Failure(_) => ()
          }
        def setSelEntry(id: Option[String]): Callback =
          Callback {
            if id.isEmpty then ReaderPageSync.focusedListingRow = None
          } >> ctx.hook6.setState.value(ctx.hook6.value.copy(focusedEntry = id))
        def setSelectionState(nextSelectedIds: Set[String], nextRangeAnchor: Option[String]): Callback =
          ctx.hook6.setState.value(
            ctx.hook6.value.copy(
              selectedIds = nextSelectedIds,
              rangeAnchor = nextRangeAnchor
            )
          )
        def setOrder(v: String): Callback =
          Callback {
            ReaderPageSync.focusedListingRow = None
          } >> ctx.hook9.setState.value(v) >> ctx.hook6.setState.value(ctx.hook6.value.copy(focusedEntry = None))
        def refreshTree: Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook1.setState.value(Some(v)).runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState(Some(msg)).runNow()
                  case Failure(_) => ()
          }
        def refreshEntries: Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                val path = entriesPath(selFeed, readType, order, 0, ctx.hook18.value, ctx.hook19.value.trim)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook4.setState(Some(v)).runNow()
                    val pageEntryCount = entryIdsFromEntriesJson(Some(v)).size
                    ReaderPageSync.hasMoreEntries = hasMoreFromPageSize(pageEntryCount, entriesPageSize)
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState(Some(msg)).runNow()
                  case Failure(_) => ()
          }
        def loadMoreEntries: Callback =
          if !hasMoreEntries || loadingMoreEntries then Callback.empty
          else
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  ReaderPageSync.loadMoreInFlight = true
                  val currentOffset = ctx.hook18.value
                  val path = entriesPath(selFeed, readType, order, currentOffset, entriesPageSize, ctx.hook19.value.trim)
                  ApiClient.getJson(path, Some(c)).onComplete:
                    case Success(Right(v)) =>
                      val fetchedCount = entryIdsFromEntriesJson(Some(v)).size
                      val merged = appendEntriesDedupById(ctx.hook4.value, v)
                      ctx.hook4.setState(merged).runNow()
                      ctx.hook18.setState.value(currentOffset + fetchedCount).runNow()
                      ReaderPageSync.hasMoreEntries = hasMoreFromPageSize(fetchedCount, entriesPageSize)
                      ReaderPageSync.loadMoreInFlight = false
                    case Success(Left(msg)) =>
                      ReaderPageSync.loadMoreInFlight = false
                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                      else ctx.hook5.setState(Some(msg)).runNow()
                    case Failure(_) =>
                      ReaderPageSync.loadMoreInFlight = false
            }
        val visibleEntryIds = entryIdsFromEntriesJson(entriesForListing)
        def toggleRowSelection(id: String, shiftKey: Boolean, focusAfterToggle: Boolean, focusedRow: Option[Value]): Callback =
          Callback {
            val current = ctx.hook6.value
            val currentSelected = current.selectedIds
            val currentAnchor = current.rangeAnchor
            val currentlySelected = currentSelected.contains(id)
            val shouldSelect = !currentlySelected
            val nextSelected =
              if shiftKey then
                applyRangeSelection(visibleEntryIds, currentSelected, currentAnchor, id, shouldSelect)
              else if shouldSelect then currentSelected + id
              else currentSelected - id
            val nextAnchor = if shiftKey then currentAnchor else Some(id)
            val nextFocused = if focusAfterToggle then Some(id) else current.focusedEntry
            if focusAfterToggle then
              ReaderPageSync.focusedListingRow = focusedRow.map(v => read(write(v)))
            ctx.hook6.setState.value(current.copy(focusedEntry = nextFocused, selectedIds = nextSelected, rangeAnchor = nextAnchor)).runNow()
          }
        def markMultiple(readValue: Boolean): Callback =
          if selectedEntryIds.isEmpty then Callback.empty
          else
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  val orderedIds = visibleEntryIds.filter(selectedEntryIds.contains)
                  val payload = buildMarkMultiplePayload(orderedIds, readValue)
                  ApiClient.postJson("/rest/entry/markMultiple", payload, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      refreshEntries.runNow()
                      refreshTree.runNow()
                      selEntry.foreach: eid =>
                        if selectedEntryIds.contains(eid) then
                          val enc = URIUtils.encodeURIComponent(eid)
                          ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                            case Success(Right(v)) => ctx.hook7.setState.value(Some(v)).runNow()
                            case _ => ()
                      setSelectionState(Set.empty[String], rangeAnchor).runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                      else ctx.hook5.setState.value(Some(msg)).runNow()
                    case Failure(_) => ()
            }
        def markCategoryScope(readValue: Boolean): Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                selFeed match
                  case None =>
                    ApiClient
                      .postJson(
                        "/rest/category/mark",
                        Obj("id" -> Str("all"), "read" -> Bool(readValue)),
                        Some(c)
                      )
                      .onComplete:
                        case Success(Right(_)) =>
                          refreshEntries.runNow()
                          refreshTree.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                          else ctx.hook5.setState.value(Some(msg)).runNow()
                        case Failure(_) => ()
                  case Some(fid) =>
                    ApiClient
                      .postJson(
                        "/rest/feed/mark",
                        Obj("id" -> Str(fid.toString), "read" -> Bool(readValue)),
                        Some(c)
                      )
                      .onComplete:
                        case Success(Right(_)) =>
                          refreshEntries.runNow()
                          refreshTree.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                          else ctx.hook5.setState.value(Some(msg)).runNow()
                        case Failure(_) => ()
          }
        def markAllReadShortcut: Callback =
          markCategoryScope(true)
        def toggleStar: Callback =
          (selEntry, entryJv) match
            case (Some(eid), Some(jv)) =>
              val o = jv.obj
              val fidOpt = o.get("feedId") match
                case Some(Num(n)) => Some(n.toLong)
                case _ => None
              val starred = o.get("starred").exists(_.bool)
              fidOpt.fold(Callback.empty): fid =>
                Callback {
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient
                        .postJson(
                          "/rest/entry/star",
                          Obj(
                            "id" -> Str(eid),
                            "feedId" -> Num(fid.toDouble),
                            "starred" -> Bool(!starred)
                          ),
                          Some(c)
                        )
                        .onComplete:
                          case Success(Right(_)) =>
                            val enc = URIUtils.encodeURIComponent(eid)
                            ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                              case Success(Right(v)) => ctx.hook7.setState.value(Some(v)).runNow()
                              case _ => ()
                            refreshEntries.runNow()
                            refreshTree.runNow()
                          case Success(Left(msg)) =>
                            if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                            else ctx.hook5.setState.value(Some(msg)).runNow()
                          case Failure(_) => ()
                }
            case _ => Callback.empty
        def persistCollapsed(next: Boolean): Callback =
          Callback {
            Option(dom.window.localStorage).foreach: ls =>
              ls.setItem(subscriptionCollapsedStorageKey, if next then "1" else "0")
          }
        def toggleSubscriptionCollapsed: Callback =
          Callback {
            val c = ctx.hook20.value
            val next = !c.subscriptionCollapsed
            ctx.hook20.setState.value(c.copy(subscriptionCollapsed = next)).runNow()
            persistCollapsed(next).runNow()
          }
        def toggleShortcutsHelp: Callback =
          Callback {
            val c = ctx.hook20.value
            ctx.hook20.setState.value(c.copy(shortcutsHelpOpen = !c.shortcutsHelpOpen)).runNow()
          }
        def toggleSiteIframe: Callback =
          Callback {
            val c = ctx.hook20.value
            ctx.hook20.setState.value(c.copy(showSiteIframe = !c.showSiteIframe)).runNow()
          }
        ReaderPageKeyDispatch.applyShortcut = (action: ReaderShortcutAction) =>
          action match
            case ReaderShortcutAction.None => ()
            case ReaderShortcutAction.NextEntry =>
              val ids = ReaderNavigation.entryIdsFromEntriesJson(entriesForListing.getOrElse(Obj()))
              ReaderNavigation.nextEntryId(ids, selEntry).foreach: id =>
                ReaderPageSync.focusedListingRow = entryRowById(entriesForListing, id).map(v => read(write(v)))
                setSelEntry(Some(id)).runNow()
            case ReaderShortcutAction.PrevEntry =>
              val ids = ReaderNavigation.entryIdsFromEntriesJson(entriesForListing.getOrElse(Obj()))
              ReaderNavigation.prevEntryId(ids, selEntry).foreach: id =>
                ReaderPageSync.focusedListingRow = entryRowById(entriesForListing, id).map(v => read(write(v)))
                setSelEntry(Some(id)).runNow()
            case ReaderShortcutAction.ToggleRead =>
              (selEntry, entryJv) match
                case (Some(_), Some(jv)) =>
                  val read = jv.obj.get("read").exists(_.bool)
                  markSelected(!read).runNow()
                case _ => ()
            case ReaderShortcutAction.Star =>
              toggleStar.runNow()
            case ReaderShortcutAction.OpenOriginal =>
              entryJv.foreach: jv =>
                jv.obj.get("url").collect { case Str(u) if u.nonEmpty => u }.foreach: u =>
                  openArticleUrl(u, entryIdString(jv)).runNow()
            case ReaderShortcutAction.MarkAllRead =>
              markAllReadShortcut.runNow()
            case ReaderShortcutAction.ToggleSubscriptionSidebar =>
              toggleSubscriptionCollapsed.runNow()
            case ReaderShortcutAction.ShowShortcutsHelp =>
              toggleShortcutsHelp.runNow()
        def markSelected(readValue: Boolean): Callback =
          selEntry.fold(Callback.empty): eid =>
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJson("/rest/entry/mark", Obj("id" -> Str(eid), "read" -> Bool(readValue)), Some(c)).onComplete:
                    case Success(Right(_)) =>
                      refreshEntries.runNow()
                      refreshTree.runNow()
                      val enc = URIUtils.encodeURIComponent(eid)
                      ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                        case Success(Right(v)) => ctx.hook7.setState.value(Some(v)).runNow()
                        case _ => ()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                      else ctx.hook5.setState.value(Some(msg)).runNow()
                    case Failure(_) => ()
            }
        def refreshSelectedFeed: Callback =
          selFeed.fold(Callback.empty): fid =>
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  ctx.hook15.setState.value(true).runNow()
                  ApiClient.getIgnoreBody(s"/rest/feed/refresh?id=$fid", Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ctx.hook15.setState.value(false).runNow()
                      refreshEntries.runNow()
                      refreshTree.runNow()
                    case Success(Left(msg)) =>
                      ctx.hook15.setState.value(false).runNow()
                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                      else ctx.hook5.setState.value(Some(msg)).runNow()
                    case Failure(_) =>
                      ctx.hook15.setState.value(false).runNow()
            }
        def refreshAllFeeds: Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                ctx.hook16.setState.value(true).runNow()
                ApiClient.getIgnoreBody("/rest/feed/refreshAll", Some(c)).onComplete:
                  case Success(Right(_)) =>
                    ctx.hook16.setState.value(false).runNow()
                    refreshEntries.runNow()
                    refreshTree.runNow()
                  case Success(Left(msg)) =>
                    ctx.hook16.setState.value(false).runNow()
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState.value(Some(msg)).runNow()
                  case Failure(ex) =>
                    ctx.hook16.setState.value(false).runNow()
                    ctx.hook5.setState.value(Some(ex.getMessage)).runNow()
          }
        def openArticleUrl(url: String, entryId: String): Callback =
          Callback {
            creds match
              case None => dom.window.open(url, "_blank", "noopener,noreferrer")
              case Some(c) =>
                val mark = Obj("id" -> Str(entryId), "read" -> true)
                ApiClient.postJson("/rest/entry/mark", mark, Some(c)).onComplete:
                  case Success(Right(_)) =>
                    refreshEntries.runNow()
                    refreshTree.runNow()
                    dom.window.open(url, "_blank", "noopener,noreferrer")
                  case _ =>
                    dom.window.open(url, "_blank", "noopener,noreferrer")
          }
        def startSubscriptionResizeFrom(startX: Double): Callback =
          Callback {
            val startWidth = effectiveSubscriptionPanePx
            val maxWidth =
              clamp(
                viewportWidth - effectiveListingPanePx - minPreviewPanePxFor(layoutMode) - 48,
                minSubscriptionPanePx,
                maxSubscriptionPanePx
              )
            val moveHandler: js.Function1[dom.MouseEvent, Unit] =
              (me: dom.MouseEvent) =>
                val next = startWidth + (me.clientX - startX).toInt
                ctx.hook13.setState
                  .value(clamp(next, minSubscriptionPanePx, maxWidth))
                  .runNow()
            var upHandler: js.Function1[dom.MouseEvent, Unit] = null
            upHandler = (_: dom.MouseEvent) =>
              dom.document.removeEventListener("mousemove", moveHandler)
              dom.document.removeEventListener("mouseup", upHandler)
            dom.document.addEventListener("mousemove", moveHandler)
            dom.document.addEventListener("mouseup", upHandler)
          }
        def startListingResizeFrom(startX: Double): Callback =
          Callback {
            val startWidth = effectiveListingPanePx
            val rightLimitFromViewport =
              viewportWidth - effectiveSubscriptionPanePx - minPreviewPanePxFor(layoutMode) - 48
            val maxListingWidth = clamp(rightLimitFromViewport, minListingPanePx, maxListingPanePx)
            val moveHandler: js.Function1[dom.MouseEvent, Unit] =
              (me: dom.MouseEvent) =>
                val next = startWidth + (me.clientX - startX).toInt
                ctx.hook14.setState
                  .value(clamp(next, minListingPanePx, maxListingWidth))
                  .runNow()
            var upHandler: js.Function1[dom.MouseEvent, Unit] = null
            upHandler = (_: dom.MouseEvent) =>
              dom.document.removeEventListener("mousemove", moveHandler)
              dom.document.removeEventListener("mouseup", upHandler)
            dom.document.addEventListener("mousemove", moveHandler)
            dom.document.addEventListener("mouseup", upHandler)
          }
        val (rootFeeds, topCategories) =
          treeJv.fold((Nil: List[CategoryTreeParse.FeedRow], Nil: List[CategoryTreeParse.SubscriptionPaneCategory]))(
            v => CategoryTreeParse.subscriptionPaneLayout(v, subscriptionSearch)
          )
        def expandSubscriptionSidebar: Callback =
          Callback {
            val c = ctx.hook20.value
            ctx.hook20.setState.value(c.copy(subscriptionCollapsed = false)).runNow()
            persistCollapsed(false).runNow()
          }
        def postCategoryCollapse(categoryId: Long, serverExpanded: Boolean): Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                val body = Obj("id" -> Num(categoryId.toDouble), "collapse" -> Bool(serverExpanded))
                ApiClient.postJson("/rest/category/collapse", body, Some(c)).onComplete:
                  case Success(Right(_)) => refreshTree.runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState.value(Some(msg)).runNow()
                  case Failure(_) => ()
          }
        def categoryHeaderClick(
            categoryId: Long,
            serverExpanded: Boolean
        ): ReactMouseEventFrom[dom.html.Element] => Callback =
          (e: ReactMouseEventFrom[dom.html.Element]) =>
            Callback(e.stopPropagation()) >> postCategoryCollapse(categoryId, serverExpanded)
        def feedRowVdom(fr: CategoryTreeParse.FeedRow, depthPx: Int) =
          <.div(
            ^.key := s"feed-${fr.id}",
            ^.boxSizing := "border-box",
            ^.textAlign := "left",
            ^.margin := "0.1rem 0",
            ^.padding := "0.25rem 0.35rem",
            ^.paddingLeft := s"${depthPx}px",
            ^.borderRadius := "4px",
            ^.cursor := "pointer",
            ^.display := "flex",
            ^.alignItems := "center",
            ^.justifyContent := "space-between",
            ^.backgroundColor := (if selFeed.contains(fr.id) then "#f0f7ff" else "transparent"),
            ^.onClick --> setSel(Some(fr.id)),
            <.span(
              ^.display := "flex",
              ^.alignItems := "center",
              ^.flex := "1",
              ^.minWidth := "0",
              ^.overflow := "hidden",
              ^.whiteSpace := "nowrap",
              ^.textOverflow := "ellipsis",
              subscriptionFaviconUrl(fr.feedUrl).fold[TagMod](EmptyVdom): icon =>
                <.img(
                  ^.src := icon,
                  ^.width := "14px",
                  ^.height := "14px",
                  ^.marginRight := "0.35rem",
                  ^.alt := ""
                ),
              fr.title
            ),
            <.span(
              ^.color := "#555",
              ^.flexShrink := "0",
              ^.marginLeft := "0.4rem",
              fr.unread.toString
            )
          )
        def categoryBlock(cat: CategoryTreeParse.SubscriptionPaneCategory, depth: Int): TagMod =
          val headerPad = 4 + depth * 12
          val feedPad = 10 + depth * 12
          TagMod(
            <.div(
              ^.key := s"cat-${cat.id}",
              ^.boxSizing := "border-box",
              ^.display := "flex",
              ^.alignItems := "center",
              ^.justifyContent := "space-between",
              ^.padding := "0.2rem 0.35rem",
              ^.paddingLeft := s"${headerPad}px",
              ^.cursor := "pointer",
              ^.fontWeight := "600",
              ^.fontSize := "0.85rem",
              ^.onClick ==> categoryHeaderClick(cat.id, cat.serverExpanded),
              <.span(
                ^.marginRight := "0.35rem",
                ^.flexShrink := "0",
                (if cat.displayExpanded then "▼" else "▶")
              ),
              <.span(
                ^.flex := "1",
                ^.minWidth := "0",
                ^.overflow := "hidden",
                ^.whiteSpace := "nowrap",
                ^.textOverflow := "ellipsis",
                cat.name
              ),
              <.span(
                ^.color := "#555",
                ^.flexShrink := "0",
                ^.marginLeft := "0.4rem",
                cat.subtreeUnread.toString
              )
            ),
            if cat.displayExpanded then
              TagMod(
                (cat.feeds.map(f => feedRowVdom(f, feedPad)) ++
                  cat.children.map(c => categoryBlock(c, depth + 1)))*
              )
            else EmptyVdom
          )
        <.div(
          ^.display := "flex",
          ^.height := "100%",
          ^.minHeight := "0",
          ^.overflow := "hidden",
          ^.fontFamily := "system-ui, sans-serif",
          if effectiveCollapsed then EmptyVdom
          else
            <.aside(
              ^.width := s"${effectiveSubscriptionPanePx}px",
              ^.flexShrink := "0",
              ^.display := "flex",
              ^.flexDirection := "column",
              ^.minHeight := "0",
              ^.overflow := "hidden",
              ^.boxSizing := "border-box",
              ^.borderRight := "1px solid #ccc",
              ^.padding := "0.5rem",
              <.div(
                ^.display := "flex",
                ^.alignItems := "center",
                ^.justifyContent := "space-between",
                ^.columnGap := "0.35rem",
                ^.minWidth := "0",
                ^.marginBottom := "0.35rem",
                <.strong(
                  ^.overflow := "hidden",
                  ^.whiteSpace := "nowrap",
                  ^.textOverflow := "ellipsis",
                  "Subscriptions"
                ),
                <.button(
                  ^.fontSize := "0.75rem",
                  ^.padding := "0.15rem 0.35rem",
                  ^.flexShrink := "0",
                  ^.onClick --> toggleSubscriptionCollapsed,
                  "Hide"
                )
              ),
            <.input(
              ^.`type` := "text",
              ^.placeholder := "Search subscriptions",
              ^.width := "100%",
              ^.boxSizing := "border-box",
              ^.margin := "0.35rem 0",
              ^.value := subscriptionSearch,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                ctx.hook10.setState.value(e.target.value)
              )
            ),
            <.div(
              ^.boxSizing := "border-box",
              ^.margin := "0.25rem 0",
              ^.onClick --> setSel(None),
              ^.cursor := "pointer",
              ^.padding := "0.25rem 0.35rem",
              ^.borderRadius := "4px",
              ^.backgroundColor := (if selFeed.isEmpty then "#f0f7ff" else "transparent"),
              if selFeed.isEmpty then <.strong(s"$treeRootDisplayName feeds")
              else s"$treeRootDisplayName feeds"
            ),
            <.div(
              ^.flex := "1",
              ^.minHeight := "0",
              ^.overflowY := "auto",
              ^.overflowX := "hidden",
              TagMod(
                (rootFeeds.map(f => feedRowVdom(f, 4)) ++ topCategories.map(c => categoryBlock(c, 0)))*
              )
            ),
            <.hr(),
            <.div(
                <.button(
                  ^.width := "100%",
                  ^.marginBottom := "0.2rem",
                  ^.onClick --> markCategoryScope(true),
                  "Mark all read"
                ),
                <.button(
                  ^.width := "100%",
                  ^.marginBottom := "0.2rem",
                  ^.onClick --> markCategoryScope(false),
                  "Mark all unread"
                ),
                if selFeed.isEmpty then
                  <.p(^.fontSize := "0.8rem", ^.color := "#666", ^.marginTop := "0.35rem", "Applies to all feeds or current subscription.")
                else
                  TagMod(
                    <.button(
                      ^.width := "100%",
                      ^.disabled := feedRefreshInProgress || refreshAllInProgress,
                      ^.onClick --> refreshSelectedFeed,
                      "Refresh feed"
                    ),
                    IndeterminateRefreshProgress.when(feedRefreshInProgress)
                  )
              ),
            <.div(
              ^.marginTop := "0.35rem",
              <.button(
                ^.width := "100%",
                ^.disabled := refreshAllInProgress || feedRefreshInProgress,
                ^.onClick --> refreshAllFeeds,
                "Refresh all feeds"
              ),
              IndeterminateRefreshProgress.when(refreshAllInProgress)
            ),
            <.p(^.marginTop := "0.5rem", ^.fontSize := "0.9rem", <.a(^.href := "#/subscriptions", "Manage subscriptions…"))
          ),
          if effectiveCollapsed then EmptyVdom
          else
            <.div(
              ^.width := "6px",
              ^.cursor := "col-resize",
              ^.backgroundColor := "#efefef",
              ^.flexShrink := "0",
              ^.onMouseDown ==> ((e: japgolly.scalajs.react.ReactMouseEventFrom[dom.html.Element]) =>
                Callback(e.preventDefault()) >> startSubscriptionResizeFrom(e.clientX)
              )
            ),
          <.main(
            ^.flexGrow := "1",
            ^.display := "flex",
            ^.flexDirection := (if layoutMode == LayoutMode.Compact then "column" else "row"),
            ^.minWidth := "0",
            ^.minHeight := "0",
            ^.overflow := "hidden",
            ^.padding := "0.75rem",
            if effectiveCollapsed then
              <.div(
                ^.flexShrink := "0",
                ^.marginRight := "0.5rem",
                ^.paddingTop := "0.25rem",
                <.button(^.onClick --> expandSubscriptionSidebar, "Feeds")
              )
            else EmptyVdom,
            <.div(
              ^.width := (if layoutMode == LayoutMode.Compact then "100%" else s"${effectiveListingPanePx}px"),
              ^.flexShrink := (if layoutMode == LayoutMode.Compact then "1" else "0"),
              ^.display := "flex",
              ^.flexDirection := "column",
              ^.minWidth := "0",
              ^.minHeight := "0",
              ^.height := (if layoutMode == LayoutMode.Compact then "45%" else "auto"),
              ^.borderRight := "1px solid #e0e0e0",
              ^.borderBottom := (if layoutMode == LayoutMode.Compact then "1px solid #e0e0e0" else "none"),
              ^.paddingRight := "0.75rem",
              err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
              <.div(
                ^.flexShrink := "0",
                ^.marginBottom := "0.5rem",
                ^.display := "flex",
                ^.alignItems := "center",
                ^.columnGap := "0.35rem",
                ^.minWidth := "0",
                ^.flexWrap := "wrap",
                <.span(^.flexShrink := "0", "Show: "),
                <.button(
                  ^.flexShrink := "0",
                  ^.onClick --> setRead("ALL"),
                  if readType == "ALL" then <.strong("All") else "All"
                ),
                <.button(
                  ^.flexShrink := "0",
                  ^.onClick --> setRead("UNREAD"),
                  if readType == "UNREAD" then <.strong("Unread") else "Unread"
                ),
                <.button(
                  ^.flexShrink := "0",
                  ^.onClick --> setRead("READ"),
                  if readType == "READ" then <.strong("Read") else "Read"
                ),
                <.span(^.marginLeft := "0.3rem", ^.flexShrink := "0", "Order: "),
                <.button(
                  ^.flexShrink := "0",
                  ^.onClick --> setOrder("DESC"),
                  if order == "DESC" then <.strong("Newest") else "Newest"
                ),
                <.button(
                  ^.flexShrink := "0",
                  ^.onClick --> setOrder("ASC"),
                  if order == "ASC" then <.strong("Oldest") else "Oldest"
                ),
                <.input(
                  ^.`type` := "text",
                  ^.placeholder := "Search posts (server)",
                  ^.flex := "1 1 12rem",
                  ^.minWidth := (if layoutMode == LayoutMode.Wide then "12rem" else "9rem"),
                  ^.value := ctx.hook11.value,
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook11.setState.value(e.target.value)
                  )
                ),
                <.button(
                  ^.flexShrink := "0",
                  ^.fontSize := "0.8rem",
                  ^.onClick --> toggleShortcutsHelp,
                  "Shortcuts (?)"
                ),
                <.span(
                  ^.flexShrink := "0",
                  ^.fontSize := "0.85rem",
                  s"Selected: ${selectedEntryIds.size}"
                ),
                <.button(
                  ^.flex := "0 1 auto",
                  ^.disabled := selectedEntryIds.isEmpty,
                  ^.onClick --> markMultiple(true),
                  "Mark selected read"
                ),
                <.button(
                  ^.flex := "0 1 auto",
                  ^.disabled := selectedEntryIds.isEmpty,
                  ^.onClick --> markMultiple(false),
                  "Mark selected unread"
                )
              ),
              if shortcutsHelpOpen then
                <.div(
                  ^.fontSize := "0.75rem",
                  ^.border := "1px solid #ccc",
                  ^.padding := "0.35rem",
                  ^.marginBottom := "0.5rem",
                  ^.backgroundColor := "#fafafa",
                  <.p(
                    "j/k next or previous · m read/unread · s star · v open original · Shift+A mark all read · h hide or show feeds"
                  )
                )
              else EmptyVdom,
              <.div(
                ^.flex := "1",
                ^.minHeight := "0",
                ^.overflowY := "auto",
                ^.onScroll ==> ((e: japgolly.scalajs.react.ReactUIEventFrom[dom.html.Element]) =>
                  Callback {
                    val el = e.currentTarget
                    val remainingPx = el.scrollHeight - el.scrollTop - el.clientHeight
                    if remainingPx <= 220 then loadMoreEntries.runNow()
                  }
                ),
                entriesForListing.fold[TagMod](<.p("Loading…")): jv =>
                  val entries: Arr = jv.obj.get("entries") match
                    case Some(a: Arr) => a
                    case _ => Arr()
                  val entryList = entries.value.toList
                  if entryList.isEmpty then <.p(^.color := "#666", "No posts in this view.")
                  else
                    TagMod(
                      <.div(
                        entryList
                          .flatMap: ev =>
                            val eo = ev.obj
                            val idOpt = eo.get("id") flatMap:
                              case Str(s) if s.nonEmpty => Some(s)
                              case Num(n) => Some(n.toString)
                              case _ => None
                            idOpt.toList.map: id =>
                              val title = eo.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                              val read = eo.get("read").exists(_.bool)
                              val starred = eo.get("starred").exists(_.bool)
                              val feedName = eo.get("feedName").collect { case Str(s) => s }
                              val published = formatPublished(eo.get("published").collect { case Num(n) => n.toLong })
                              val rowFocused = selEntry.contains(id)
                              val rowSelected = selectedEntryIds.contains(id)
                              <.div(
                                ^.key := id,
                                ^.padding := "0.35rem 0.4rem",
                                ^.borderBottom := "1px solid #eee",
                                ^.cursor := "pointer",
                                ^.borderLeft := (if rowFocused then "3px solid #3b82f6" else "3px solid transparent"),
                                ^.backgroundColor := (if rowSelected then "#f0f7ff" else "transparent"),
                                ^.onClick ==> ((e: ReactMouseEventFrom[dom.html.Div]) =>
                                  toggleRowSelection(id, e.shiftKey, focusAfterToggle = true, focusedRow = Some(ev))
                                ),
                                <.div(
                                  ^.display := "flex",
                                  ^.alignItems := "center",
                                  ^.minWidth := "0",
                                  <.input(
                                    ^.`type` := "checkbox",
                                    ^.checked := rowSelected,
                                    ^.marginRight := "0.4rem",
                                    ^.onClick ==> ((e: ReactMouseEventFrom[dom.html.Input]) =>
                                        Callback(e.stopPropagation()) >>
                                        toggleRowSelection(id, e.shiftKey, focusAfterToggle = false, focusedRow = None)
                                    )
                                  ),
                                  if starred then
                                    <.span(^.marginRight := "0.25rem", ^.flexShrink := "0", "★")
                                  else EmptyVdom,
                                  if read then
                                    <.span(
                                      ^.color := "#888",
                                      ^.overflow := "hidden",
                                      ^.whiteSpace := "nowrap",
                                      ^.textOverflow := "ellipsis",
                                      title
                                    )
                                  else
                                    <.strong(
                                      ^.overflow := "hidden",
                                      ^.whiteSpace := "nowrap",
                                      ^.textOverflow := "ellipsis",
                                      title
                                    )
                                ),
                                <.div(
                                  ^.fontSize := "0.8rem",
                                  ^.color := "#666",
                                  ^.display := "flex",
                                  ^.alignItems := "center",
                                  ^.columnGap := "0.35rem",
                                  ^.minWidth := "0",
                                  <.span(
                                    ^.overflow := "hidden",
                                    ^.whiteSpace := "nowrap",
                                    ^.textOverflow := "ellipsis",
                                    feedName.getOrElse("")
                                  ),
                                  <.span(^.flexShrink := "0", published)
                                ),
                              )
                          .toIndexedSeq*
                      ),
                      EmptyVdom
                    )
              )
            ),
            if showListingResizer then
              <.div(
                ^.width := "6px",
                ^.cursor := "col-resize",
                ^.backgroundColor := "#efefef",
                ^.flexShrink := "0",
                ^.onMouseDown ==> ((e: japgolly.scalajs.react.ReactMouseEventFrom[dom.html.Element]) =>
                  Callback(e.preventDefault()) >> startListingResizeFrom(e.clientX)
                )
              )
            else EmptyVdom,
            <.div(
              ^.flex := "1",
              ^.minWidth := "0",
              ^.minHeight := "0",
              ^.height := (if layoutMode == LayoutMode.Compact then "55%" else "auto"),
              ^.paddingLeft := "0.75rem",
              ^.overflowY := "auto",
              entryJv.fold[TagMod](
                <.p(^.color := "#888", "Select an article to read.")
              ): dj =>
                val o = dj.obj
                val title = o.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                val url = o.get("url").collect { case Str(s) => s }
                val content = o.get("content").collect { case Str(s) => s }.getOrElse("")
                val maxChars = if fullArticle then 10_000_000 else settings.previewMaxChars
                val previewTextOnly = truncateText(stripHtmlToText(content), maxChars)
                val previewHtml = truncateText(content, maxChars)
                val selectedRead = o.get("read").exists(_.bool)
                val starred = o.get("starred").exists(_.bool)
                val eid = entryIdString(dj)
                <.div(
                  <.h2(^.fontSize := "1.15rem", ^.marginTop := "0", title),
                  <.div(
                    ^.display := "flex",
                    ^.alignItems := "center",
                    ^.columnGap := "0.35rem",
                    ^.flexWrap := (if layoutMode == LayoutMode.Wide then "nowrap" else "wrap"),
                    <.button(^.marginRight := "0.35rem", ^.onClick --> markSelected(true), "Mark read"),
                    <.button(^.marginRight := "0.35rem", ^.onClick --> markSelected(false), "Mark unread"),
                    <.button(
                      ^.marginRight := "0.35rem",
                      ^.onClick --> toggleStar,
                      if starred then "Unstar" else "Star"
                    ),
                    " ",
                    if selectedRead then <.span(^.color := "#666", "read") else <.span(^.color := "#1a6f2b", "unread")
                  ),
                  <.p(
                    <.label(
                      <.input(
                        ^.`type` := "checkbox",
                        ^.checked := fullArticle,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          Callback {
                            val checked = e.target.checked
                            val c = ctx.hook20.value
                            ctx.hook20.setState.value(c.copy(fullArticle = checked)).runNow()
                            Option(dom.window.localStorage).foreach: ls =>
                              ls.setItem(fullArticleStorageKey, if checked then "1" else "0")
                          }
                        )
                      ),
                      " Full article (no truncation)"
                    )
                  ),
                  url.fold[TagMod](EmptyVdom): u =>
                    TagMod(
                      <.p(
                        <.a(
                          ^.href := "#",
                          ^.onClick ==> ((e: japgolly.scalajs.react.ReactEvent) =>
                            Callback(e.preventDefault()) >> openArticleUrl(u, eid)
                          ),
                          "Open original in new tab →"
                        )
                      ),
                      <.p(
                        <.button(
                          ^.fontSize := "0.85rem",
                          ^.onClick --> toggleSiteIframe,
                          if showSiteIframe then "Hide embedded site view" else "View on site (embedded, may be blocked)"
                        )
                      ),
                      if showSiteIframe then
                        <.iframe(
                          ^.title := "Embedded origin (prefer Open original for untrusted sites)",
                          ^.src := u,
                          ^.width := "100%",
                          ^.height := "480px",
                          ^.border := "1px solid #ccc",
                          ^.marginTop := "0.35rem"
                        )
                      else EmptyVdom
                    ),
                  if settings.previewIncludeImages then
                    <.div(^.dangerouslySetInnerHtml := previewHtml)
                  else
                    <.pre(
                      ^.whiteSpace := "pre-wrap",
                      ^.fontFamily := "system-ui, sans-serif",
                      ^.fontSize := "0.95rem",
                      ^.lineHeight := "1.5",
                      previewTextOnly
                    ),
                  <.p(
                    ^.fontSize := "0.8rem",
                    ^.color := "#666",
                    if fullArticle then
                      "Full article shown. Auto-mark after " + settings.dwellSeconds.toString + "s or when opening the link."
                    else
                      s"Preview max ${settings.previewMaxChars} chars (toggle full article above). Auto-mark after ${settings.dwellSeconds}s or when opening the link."
                  )
                )
            )
          )
        )
