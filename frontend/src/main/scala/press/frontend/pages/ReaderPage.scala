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
import press.frontend.reader.ReaderEntryModel
import press.frontend.reader.ReaderKeyboard
import press.frontend.reader.ReaderLayoutModel
import press.frontend.reader.ReaderNavigation
import press.frontend.reader.ReaderRealtimeModel
import press.frontend.reader.ReaderSettings
import press.frontend.reader.ReaderShortcutAction
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js
import scala.scalajs.js.URIUtils
import scala.util.Try
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class ReaderProps(
  onLogout: Callback,
  treeReloadIntervalMs: Long,
  keywords: String,
  shortcutsHelpOpen: Boolean,
  onToggleShortcutsHelp: Callback
)

object ReaderPage:
  given Reusability[ReaderProps] = Reusability.always

  private final case class ReaderChrome(
      subscriptionCollapsed: Boolean,
      fullArticle: Boolean,
      showSiteIframe: Boolean,
      viewportWidth: Int
  )

  private final case class EntrySelection(
      focusedEntry: Option[String],
      selectedIds: Set[String],
      rangeAnchor: Option[String]
  )

  private final case class EntriesViewState(
      entries: Option[Value],
      retainedReadRows: Vector[Value]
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
      sel: Option[String],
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
        s"/rest/feed/entries?id=${URIUtils.encodeURIComponent(id)}&readType=$rt&order=$ord&offset=$offset&limit=$limit&includeContent=false$kwPart"

  private def formatPublished(epochMillis: Option[Long]): String =
    epochMillis
      .flatMap(ms => Try(new js.Date(ms.toDouble).toLocaleString()).toOption)
      .getOrElse("Unknown date")

  private def clearDwellTimer(h: Option[Int]): Unit =
    h.foreach(dom.window.clearTimeout)

  private val subscriptionPaneStorageKey = "press.reader.subscriptionPanePx"
  private val listingPaneStorageKey = "press.reader.listingPanePx"

  private def readStoredInt(key: String): Option[Int] =
    Option(dom.window.localStorage)
      .flatMap(ls => Option(ls.getItem(key)))
      .flatMap(raw => Try(raw.toInt).toOption)

  private def withReadingMode(body: Value, mode: String): Value =
    val cp = read(write(body))
    cp.obj.update("readingMode", Str(mode))
    cp

  private object ReaderPageSync:
    @volatile var selFeed: Option[String] = None
    @volatile var selEntry: Option[String] = None
    @volatile var readType: String = "UNREAD"
    @volatile var order: String = "DESC"
    @volatile var entriesLimit: Int = entriesPageSize
    @volatile var postKeywords: String = ""
    @volatile var subscriptionCollapsed: Boolean = false
    @volatile var focusedListingRow: Option[Value] = None
    @volatile var skipNextAutoReadForId: Option[String] = None
    @volatile var hasMoreEntries: Boolean = true
    @volatile var loadMoreInFlight: Boolean = false
    @volatile var pollHandle: Option[Int] = None
    def updateKeys(sf: Option[String], se: Option[String], rt: String, o: String, lim: Int, kw: String, collapsed: Boolean): Unit =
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
    @volatile var lastEventAtMs: Option[Double] = None
    @volatile var lastSyncAtMs: Option[Double] = None
    @volatile var visListener: Option[js.Function1[dom.Event, Unit]] = None
    @volatile var focusListener: Option[js.Function1[dom.Event, Unit]] = None
    @volatile var onlineListener: Option[js.Function1[dom.Event, Unit]] = None
    def clearReconnect(): Unit =
      reconnectHandle.foreach(dom.window.clearTimeout)
      reconnectHandle = None
    def clearDebounce(): Unit =
      eventDebounceHandle.foreach(dom.window.clearTimeout)
      eventDebounceHandle = None
    def closeEventSource(): Unit =
      closeHandle.foreach(_.close())
      closeHandle = None
      lastEventAtMs = None
    def clearListeners(): Unit =
      visListener.foreach(fn => dom.document.removeEventListener("visibilitychange", fn))
      visListener = None
      focusListener.foreach(fn => dom.window.removeEventListener("focus", fn))
      focusListener = None
      onlineListener.foreach(fn => dom.window.removeEventListener("online", fn))
      onlineListener = None
    def clearAll(): Unit =
      clearListeners()
      closeEventSource()
      clearReconnect()
      clearDebounce()

  private object ReaderPageKeyDispatch:
    @volatile var applyShortcut: ReaderShortcutAction => Unit = _ => ()

  val component =
    ScalaFn
      .withHooks[ReaderProps]
      .useState(Option.empty[Value])
      .useState(Option.empty[String])
      .useState("UNREAD")
      .useState(EntriesViewState(None, Vector.empty))
      .useState(Option.empty[String])
      .useState(EntrySelection(None, Set.empty, None))
      .useState(Option.empty[Value])
      .useState(Option.empty[Int])
      .useState("DESC")
      .useState("")
      .useState(ReaderSettings(3, 2000, true))
      .useState(ReaderLayoutModel.defaultSubscriptionPanePx)
      .useState(ReaderLayoutModel.defaultListingPanePx)
      .useState(false)
      .useState(false)
      .useState(Option.empty[Value])
      .useState(entriesPageSize)
      .useState("")
      .useState(ReaderChrome(false, false, false, dom.window.innerWidth.toInt))
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                case Success(Right(sv)) =>
                  ctx.hook16.setState.value(Some(sv)).runNow()
                  sv.obj.get("readingMode") match
                    case Some(Str(rm)) if rm == "UNREAD" || rm == "ALL" || rm == "READ" =>
                      ctx.hook3.setState.value(rm).runNow()
                    case _ => ()
                  ctx.hook11.setState.value(ReaderEntryModel.settingsFrom(sv)).runNow()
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
            .map(v => ReaderLayoutModel.clamp(v, ReaderLayoutModel.minSubscriptionPaneWidth, ReaderLayoutModel.maxSubscriptionPaneWidth))
            .foreach(v => ctx.hook12.setState.value(v).runNow())
          readStoredInt(listingPaneStorageKey)
            .map(v => ReaderLayoutModel.clamp(v, ReaderLayoutModel.minListingPaneWidth, ReaderLayoutModel.maxListingPaneWidth))
            .foreach(v => ctx.hook13.setState.value(v).runNow())
          Option(dom.window.localStorage).foreach: ls =>
            val collapsed =
              Option(ls.getItem(subscriptionCollapsedStorageKey)).exists(r =>
                r == "1" || r.equalsIgnoreCase("true")
              )
            val full =
              Option(ls.getItem(fullArticleStorageKey)).exists(r => r == "1" || r.equalsIgnoreCase("true"))
            ctx.hook19
              .setState
              .value(ReaderChrome(collapsed, full, false, dom.window.innerWidth.toInt))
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
              val c = ctx.hook19.value
              ctx.hook19.setState.value(c.copy(viewportWidth = dom.window.innerWidth.toInt)).runNow()
          dom.window.addEventListener("resize", onResize)
          dom.window.addEventListener("orientationchange", onResize)
        }
      }
      .useEffectWithDepsBy(ctx => ctx.props.keywords) { ctx => rawSearch =>
        Callback {
          ReaderSearchDebounce.clear()
          val tid =
            dom.window.setTimeout(
              () => {
                ctx.hook18.setState.value(rawSearch.trim).runNow()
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
            ReaderRealtimeSync.lastSyncAtMs = Some(js.Date.now())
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
                  case Success(Right(v)) =>
                    ctx.hook4.modState(_.copy(entries = Some(v))).runNow()
                  case Success(Left(msg)) => onErr(msg)
                  case Failure(_) => ()
                ReaderPageSync.selEntry.foreach: eid =>
                  val enc = URIUtils.encodeURIComponent(eid)
                  ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                    case Success(Right(v)) =>
                      val canonicalId = ReaderEntryModel.entryIdString(v)
                      ctx.hook4.modState: s =>
                        val nextEntries =
                          if canonicalId.nonEmpty && canonicalId != eid then
                            ReaderEntryModel.promoteEntryId(s.entries, eid, v)
                          else s.entries
                        val nextRetained = ReaderEntryModel.promoteRetainedRow(s.retainedReadRows, eid, v)
                        EntriesViewState(nextEntries, nextRetained)
                      .runNow()
                      if ReaderPageSync.selEntry.contains(eid) ||
                        ReaderPageSync.focusedListingRow.exists(ReaderEntryModel.sameLogicalEntry(_, v))
                      then
                        ctx.hook7.setState(Some(v)).runNow()
                        ReaderPageSync.focusedListingRow = Some(read(write(v)))
                        if canonicalId.nonEmpty && canonicalId != eid then
                          ReaderPageSync.skipNextAutoReadForId = Some(canonicalId)
                          ctx.hook6.modState: curSel =>
                            val (nf, ns, na) =
                              ReaderEntryModel.reconcilePromotedId(
                                curSel.focusedEntry,
                                curSel.selectedIds,
                                curSel.rangeAnchor,
                                eid,
                                canonicalId
                              )
                            EntrySelection(nf, ns, na)
                          .runNow()
                    case Success(Left(msg)) => onErr(msg)
                    case Failure(_) => ()
          def runSyncDebounced(): Unit =
            ReaderRealtimeSync.clearDebounce()
            val h =
              dom.window.setTimeout(
                () =>
                  if dom.document.visibilityState == "visible" then runSync()
                ,
                ReaderRealtimeModel.sseEventDebounceMs
              )
            ReaderRealtimeSync.eventDebounceHandle = Some(h)
          def connectSse(): Unit =
            ReaderRealtimeSync.closeEventSource()
            ReaderRealtimeSync.clearReconnect()
            Session.load() match
              case None => ()
              case Some(c) =>
                ApiClient.issueUiEventsToken(Some(c)).onComplete:
                  case Success(Right(token)) =>
                    ApiClient.openUiEvents(
                      token,
                      onMessage = raw =>
                        ReaderRealtimeSync.lastEventAtMs = Some(js.Date.now())
                        ReaderRealtimeModel.parseUiUpdateSignal(raw).foreach: (treeChanged, entriesChanged) =>
                          if treeChanged || entriesChanged then runSyncDebounced(),
                      onError = () =>
                        ReaderRealtimeSync.closeEventSource()
                        ReaderRealtimeSync.clearReconnect()
                        val rh = dom.window.setTimeout(() => connectSse(), ReaderRealtimeModel.sseReconnectAfterOpenMs)
                        ReaderRealtimeSync.reconnectHandle = Some(rh)
                    ) match
                      case Left(_) =>
                        ReaderRealtimeSync.clearReconnect()
                        val rh = dom.window.setTimeout(() => connectSse(), ReaderRealtimeModel.sseReconnectAfterOpenMs)
                        ReaderRealtimeSync.reconnectHandle = Some(rh)
                      case Right(handle) =>
                        ReaderRealtimeSync.closeEventSource()
                        ReaderRealtimeSync.closeHandle = Some(handle)
                        ReaderRealtimeSync.lastEventAtMs = Some(js.Date.now())
                  case Success(Left(_)) =>
                    ReaderRealtimeSync.clearReconnect()
                    val rh = dom.window.setTimeout(() => connectSse(), ReaderRealtimeModel.sseReconnectAfterTokenMs)
                    ReaderRealtimeSync.reconnectHandle = Some(rh)
                  case Failure(_) =>
                    ReaderRealtimeSync.clearReconnect()
                    val rh = dom.window.setTimeout(() => connectSse(), ReaderRealtimeModel.sseReconnectAfterTokenMs)
                    ReaderRealtimeSync.reconnectHandle = Some(rh)
          def ensureSseHealthy(nowMs: Double): Unit =
            val handleOpt = ReaderRealtimeSync.closeHandle
            val closed = handleOpt.exists(_.isClosed())
            if ReaderRealtimeModel.shouldReconnectSse(handleOpt.isDefined, closed, ReaderRealtimeSync.lastEventAtMs, nowMs)
            then connectSse()
          val visHandler: js.Function1[dom.Event, Unit] =
            (_: dom.Event) =>
              if dom.document.visibilityState == "visible" then
                val now = js.Date.now()
                runSync()
                ensureSseHealthy(now)
          val focusHandler: js.Function1[dom.Event, Unit] =
            (_: dom.Event) =>
              if dom.document.visibilityState == "visible" then
                val now = js.Date.now()
                if ReaderRealtimeModel.shouldSyncOnFocus(ReaderRealtimeSync.lastSyncAtMs, now) then runSync()
                ensureSseHealthy(now)
          val onlineHandler: js.Function1[dom.Event, Unit] =
            (_: dom.Event) =>
              if dom.document.visibilityState == "visible" then runSync()
              connectSse()
          ReaderPageSync.clearPoll()
          ReaderRealtimeSync.clearAll()
          dom.document.addEventListener("visibilitychange", visHandler)
          dom.window.addEventListener("focus", focusHandler)
          dom.window.addEventListener("online", onlineHandler)
          ReaderRealtimeSync.visListener = Some(visHandler)
          ReaderRealtimeSync.focusListener = Some(focusHandler)
          ReaderRealtimeSync.onlineListener = Some(onlineHandler)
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
      .useEffectWithDepsBy(ctx => (ctx.hook12.value, ctx.hook13.value)) { _ => dims =>
        Callback {
          Option(dom.window.localStorage).foreach: ls =>
            ls.setItem(subscriptionPaneStorageKey, dims._1.toString)
            ls.setItem(listingPaneStorageKey, dims._2.toString)
        }
      }
      .useEffectWithDepsBy(ctx => (ctx.hook2.value, ctx.hook3.value, ctx.hook9.value, ctx.hook18.value)) {
        ctx => key =>
          Callback {
            clearDwellTimer(ctx.hook8.value)
            ctx.hook8.setState.value(None).runNow()
            ReaderPageSync.focusedListingRow = None
            ReaderPageSync.skipNextAutoReadForId = None
            ctx.hook4.modState(_.copy(retainedReadRows = Vector.empty)).runNow()
            ctx.hook6.setState.value(EntrySelection(None, Set.empty, None)).runNow()
            ctx.hook7.setState.value(None).runNow()
            ctx.hook17.setState.value(entriesPageSize).runNow()
            ReaderPageSync.hasMoreEntries = true
            ReaderPageSync.loadMoreInFlight = false
            creds match
              case None => ()
              case Some(c) =>
                val path = entriesPath(key._1, key._2, key._3, 0, entriesPageSize, key._4.trim)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook4.setState(EntriesViewState(Some(v), Vector.empty)).runNow()
                    val pageEntryCount = ReaderEntryModel.entryIdsFromEntriesJson(Some(v)).size
                    ctx.hook17.setState.value(pageEntryCount).runNow()
                    ReaderPageSync.hasMoreEntries = ReaderEntryModel.hasMoreFromPageSize(pageEntryCount, entriesPageSize)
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
          def promoteDetailState(requestedId: String, detailJson: Value): Unit =
            val canonicalId = ReaderEntryModel.entryIdString(detailJson)
            ctx.hook4.modState: s =>
              val nextEntries =
                if canonicalId.nonEmpty && canonicalId != requestedId then
                  ReaderEntryModel.promoteEntryId(s.entries, requestedId, detailJson)
                else s.entries
              val nextRetained = ReaderEntryModel.promoteRetainedRow(s.retainedReadRows, requestedId, detailJson)
              EntriesViewState(nextEntries, nextRetained)
            .runNow()
            val stillFocused =
              ReaderPageSync.selEntry.contains(requestedId) ||
                ReaderPageSync.focusedListingRow.exists(ReaderEntryModel.sameLogicalEntry(_, detailJson))
            if stillFocused then
              ctx.hook7.setState(Some(detailJson)).runNow()
              ReaderPageSync.focusedListingRow = Some(read(write(detailJson)))
              if canonicalId.nonEmpty && canonicalId != requestedId then
                ReaderPageSync.skipNextAutoReadForId = Some(canonicalId)
                ctx.hook6.modState: curSel =>
                  val (nf, ns, na) =
                    ReaderEntryModel.reconcilePromotedId(
                      curSel.focusedEntry,
                      curSel.selectedIds,
                      curSel.rangeAnchor,
                      requestedId,
                      canonicalId
                    )
                  EntrySelection(nf, ns, na)
                .runNow()
          creds match
            case None => ()
            case Some(c) =>
              selOpt match
                case None =>
                  ctx.hook7.setState.value(None).runNow()
                case Some(eid) if ReaderPageSync.skipNextAutoReadForId.contains(eid) =>
                  ReaderPageSync.skipNextAutoReadForId = None
                case Some(eid) =>
                  val enc = URIUtils.encodeURIComponent(eid)
                  ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                    case Success(Right(v)) =>
                      if ReaderPageSync.selEntry.contains(eid) then
                        promoteDetailState(eid, v)
                        val activeId =
                          val cid = ReaderEntryModel.entryIdString(v)
                          if cid.nonEmpty then cid else eid
                        val eo = v.obj
                        val read = eo.get("read").exists(_.bool)
                        if !read then
                          val dwellMs = ctx.hook11.value.dwellSeconds * 1000
                          val tid =
                            dom.window.setTimeout(
                              () => {
                                creds match
                                  case None => ()
                                  case Some(c2) =>
                                    if ReaderPageSync.selEntry.contains(activeId) then
                                      val mark = Obj("id" -> Str(activeId), "read" -> true)
                                      ApiClient.postJson("/rest/entry/mark", mark, Some(c2)).onComplete:
                                        case Success(Right(_)) =>
                                          ReaderPageSync.focusedListingRow =
                                            ReaderPageSync.focusedListingRow
                                              .filter(row => ReaderEntryModel.entryIdString(row) == activeId)
                                              .map(row => ReaderEntryModel.withReadState(row, readValue = true))
                                          ctx.hook4.modState: s =>
                                            val rowToRetain =
                                              ReaderEntryModel
                                                .entryRowById(s.entries, activeId)
                                                .orElse(
                                                  ReaderPageSync.focusedListingRow.filter(r =>
                                                    ReaderEntryModel.entryIdString(r) == activeId
                                                  )
                                                )
                                                .getOrElse(v)
                                            val nextEntries =
                                              ReaderEntryModel
                                                .updateEntriesReadState(s.entries, activeId, readValue = true)
                                                .orElse(s.entries)
                                            val nextRetained =
                                              if ReaderPageSync.readType == "UNREAD" then
                                                ReaderEntryModel.upsertRetainedReadRow(s.retainedReadRows, rowToRetain)
                                              else s.retainedReadRows
                                            EntriesViewState(nextEntries, nextRetained)
                                          .runNow()
                                          ApiClient.getJson("/rest/category/get", Some(c2)).onComplete:
                                            case Success(Right(jv)) =>
                                              ctx.hook1.setState.value(Some(jv)).runNow()
                                            case _ => ()
                                          val enc2 = URIUtils.encodeURIComponent(activeId)
                                          ApiClient.getJson(s"/rest/entry/get?id=$enc2", Some(c2)).onComplete:
                                            case Success(Right(jv)) =>
                                              promoteDetailState(activeId, jv)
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
        val merged = ReaderEntryModel.entriesJsonWithRetainedReadRows(
          ctx.hook4.value.entries,
          ctx.hook4.value.retainedReadRows,
          ctx.hook3.value,
          ctx.hook9.value
        )
        ReaderEntryModel.entryIdsFromEntriesJson(merged).mkString("\u001f")
      } { ctx => _ =>
        Callback {
          val merged = ReaderEntryModel.entriesJsonWithRetainedReadRows(
            ctx.hook4.value.entries,
            ctx.hook4.value.retainedReadRows,
            ctx.hook3.value,
            ctx.hook9.value
          )
          val visibleIds = ReaderEntryModel.entryIdsFromEntriesJson(merged)
          val focused = ctx.hook6.value.focusedEntry
          val readTy = ctx.hook3.value
          if readTy == "UNREAD" && focused.exists(f => !visibleIds.contains(f)) then
            ()
          else
            val (nextSelected, nextAnchor) =
              ReaderEntryModel.reconcileSelection(ctx.hook6.value.selectedIds, ctx.hook6.value.rangeAnchor, visibleIds)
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
        val entriesState = ctx.hook4.value
        val entriesJv = entriesState.entries
        val retainedReadRows = entriesState.retainedReadRows
        val err = ctx.hook5.value
        val selEntry = ctx.hook6.value.focusedEntry
        val entryJv = ctx.hook7.value
        val entriesForListing =
          ReaderEntryModel.entriesJsonWithRetainedReadRows(
            entriesJv,
            retainedReadRows,
            readType,
            ctx.hook9.value
          )
        val selectedEntryIds = ctx.hook6.value.selectedIds
        val rangeAnchor = ctx.hook6.value.rangeAnchor
        val order = ctx.hook9.value
        val entriesLimit = ctx.hook17.value
        val postKeywordsDebounced = ctx.hook18.value
        val hasMoreEntries = ReaderPageSync.hasMoreEntries
        val loadingMoreEntries = ReaderPageSync.loadMoreInFlight
        val chrome = ctx.hook19.value
        val subscriptionCollapsed = chrome.subscriptionCollapsed
        val fullArticle = chrome.fullArticle
        val showSiteIframe = chrome.showSiteIframe
        val shortcutsHelpOpen = ctx.props.shortcutsHelpOpen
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
        val settings = ctx.hook11.value
        val subscriptionPanePx = ctx.hook12.value
        val listingPanePx = ctx.hook13.value
        val feedRefreshInProgress = ctx.hook14.value
        val refreshAllInProgress = ctx.hook15.value
        val viewportWidth = chrome.viewportWidth
        val layoutMode = ReaderLayoutModel.layoutModeForWidth(viewportWidth)
        val effectiveCollapsed = subscriptionCollapsed || layoutMode == ReaderLayoutModel.LayoutMode.Compact
        val (effectiveSubscriptionPanePx, effectiveListingPanePx) =
          ReaderLayoutModel.effectivePaneWidthsFor(
            viewportWidth,
            subscriptionPanePx,
            listingPanePx,
            subscriptionCollapsed
          )
        val showListingResizer = layoutMode == ReaderLayoutModel.LayoutMode.Wide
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
        def refreshEntries(clearRetained: Boolean, resetPageLimit: Boolean = false): Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                if clearRetained then
                  clearDwellTimer(ctx.hook8.value)
                  ctx.hook8.setState.value(None).runNow()
                  ctx.hook4.modState(_.copy(retainedReadRows = Vector.empty)).runNow()
                  if resetPageLimit then
                    ctx.hook17.setState.value(entriesPageSize).runNow()
                val limit = if resetPageLimit then entriesPageSize else ctx.hook17.value
                val path = entriesPath(selFeed, readType, order, 0, limit, ctx.hook18.value.trim)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook4.modState: s =>
                      if clearRetained then EntriesViewState(Some(v), Vector.empty)
                      else s.copy(entries = Some(v))
                    .runNow()
                    val pageEntryCount = ReaderEntryModel.entryIdsFromEntriesJson(Some(v)).size
                    if resetPageLimit then
                      ctx.hook17.setState.value(pageEntryCount).runNow()
                    ReaderPageSync.hasMoreEntries = ReaderEntryModel.hasMoreFromPageSize(pageEntryCount, entriesPageSize)
                    if clearRetained then
                      val freshIds = ReaderEntryModel.entryIdsFromEntriesJson(Some(v))
                      ctx.hook6.modState: curSel =>
                        val (nextSelected, nextAnchor) =
                          ReaderEntryModel.reconcileSelection(curSel.selectedIds, curSel.rangeAnchor, freshIds)
                        val nextFocused = curSel.focusedEntry.filter(freshIds.contains)
                        if nextFocused.isEmpty then ReaderPageSync.focusedListingRow = None
                        EntrySelection(nextFocused, nextSelected, nextAnchor)
                      .runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState(Some(msg)).runNow()
                  case Failure(_) => ()
          }
        def refreshListView: Callback =
          refreshEntries(clearRetained = true, resetPageLimit = true) >> refreshTree
        def setSel(f: Option[String]): Callback =
          if f == selFeed then refreshListView
          else ctx.hook2.setState.value(f)
        def setRead(t: String): Callback =
          if t == readType then refreshListView
          else
            ctx.hook3.setState.value(t) >> Callback {
              creds match
                case None => ()
                case Some(c) =>
                  ctx.hook16.value match
                    case None => ()
                    case Some(body) =>
                      val payload = withReadingMode(body, t)
                      ApiClient.postJson("/rest/user/settings", payload, Some(c)).onComplete:
                        case Success(Right(_)) => ctx.hook16.setState.value(Some(payload)).runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                          else ctx.hook5.setState.value(Some(msg)).runNow()
                        case Failure(_) => ()
            }
        def setSelEntry(id: Option[String]): Callback =
          Callback {
            if id.isEmpty then ReaderPageSync.focusedListingRow = None
          } >> ctx.hook6.setState.value(ctx.hook6.value.copy(focusedEntry = id))
        def focusRow(id: String, row: Value): Callback =
          Callback {
            ReaderPageSync.focusedListingRow = Some(read(write(row)))
          } >> setSelEntry(Some(id))
        def setSelectionState(nextSelectedIds: Set[String], nextRangeAnchor: Option[String]): Callback =
          ctx.hook6.setState.value(
            ctx.hook6.value.copy(
              selectedIds = nextSelectedIds,
              rangeAnchor = nextRangeAnchor
            )
          )
        def setOrder(v: String): Callback =
          if v == order then refreshListView
          else
            Callback {
              ReaderPageSync.focusedListingRow = None
            } >> ctx.hook9.setState.value(v) >> ctx.hook6.setState.value(ctx.hook6.value.copy(focusedEntry = None))
        def loadMoreEntries: Callback =
          if !hasMoreEntries || loadingMoreEntries then Callback.empty
          else
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  ReaderPageSync.loadMoreInFlight = true
                  val currentOffset =
                    if readType == "UNREAD" then ReaderEntryModel.unreadCountInEntriesJson(entriesForListing)
                    else ctx.hook17.value
                  val path = entriesPath(selFeed, readType, order, currentOffset, entriesPageSize, ctx.hook18.value.trim)
                  ApiClient.getJson(path, Some(c)).onComplete:
                    case Success(Right(v)) =>
                      val fetchedCount = ReaderEntryModel.entryIdsFromEntriesJson(Some(v)).size
                      ctx.hook4.modState: s =>
                        s.copy(entries = ReaderEntryModel.appendEntriesDedupById(s.entries, v))
                      .runNow()
                      ctx.hook17.setState.value(currentOffset + fetchedCount).runNow()
                      ReaderPageSync.hasMoreEntries = ReaderEntryModel.hasMoreFromPageSize(fetchedCount, entriesPageSize)
                      ReaderPageSync.loadMoreInFlight = false
                    case Success(Left(msg)) =>
                      ReaderPageSync.loadMoreInFlight = false
                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                      else ctx.hook5.setState(Some(msg)).runNow()
                    case Failure(_) =>
                      ReaderPageSync.loadMoreInFlight = false
            }
        val visibleEntryIds = ReaderEntryModel.entryIdsFromEntriesJson(entriesForListing)
        def toggleRowSelection(id: String, shiftKey: Boolean, focusAfterToggle: Boolean, focusedRow: Option[Value]): Callback =
          Callback {
            val current = ctx.hook6.value
            val currentSelected = current.selectedIds
            val currentAnchor = current.rangeAnchor
            val currentlySelected = currentSelected.contains(id)
            val shouldSelect = !currentlySelected
            val nextSelected =
              if shiftKey then
                ReaderEntryModel.applyRangeSelection(visibleEntryIds, currentSelected, currentAnchor, id, shouldSelect)
              else if shouldSelect then currentSelected + id
              else currentSelected - id
            val nextAnchor = if shiftKey then currentAnchor else Some(id)
            val nextFocused = if focusAfterToggle then Some(id) else current.focusedEntry
            if focusAfterToggle then
              ReaderPageSync.focusedListingRow = focusedRow.map(v => read(write(v)))
            ctx.hook6.setState.value(current.copy(focusedEntry = nextFocused, selectedIds = nextSelected, rangeAnchor = nextAnchor)).runNow()
          }
        def applyDetailResponse(requestedId: String, v: Value): Unit =
          val canonicalId = ReaderEntryModel.entryIdString(v)
          ctx.hook4.modState: s =>
            val nextEntries =
              if canonicalId.nonEmpty && canonicalId != requestedId then
                ReaderEntryModel.promoteEntryId(s.entries, requestedId, v)
              else s.entries
            val nextRetained = ReaderEntryModel.promoteRetainedRow(s.retainedReadRows, requestedId, v)
            EntriesViewState(nextEntries, nextRetained)
          .runNow()
          if ReaderPageSync.selEntry.contains(requestedId) ||
            ReaderPageSync.focusedListingRow.exists(ReaderEntryModel.sameLogicalEntry(_, v))
          then
            ctx.hook7.setState.value(Some(v)).runNow()
            ReaderPageSync.focusedListingRow = Some(read(write(v)))
            if canonicalId.nonEmpty && canonicalId != requestedId then
              ReaderPageSync.skipNextAutoReadForId = Some(canonicalId)
              ctx.hook6.modState: curSel =>
                val (nf, ns, na) =
                  ReaderEntryModel.reconcilePromotedId(
                    curSel.focusedEntry,
                    curSel.selectedIds,
                    curSel.rangeAnchor,
                    requestedId,
                    canonicalId
                  )
                EntrySelection(nf, ns, na)
              .runNow()
        def markMultiple(readValue: Boolean): Callback =
          if selectedEntryIds.isEmpty then Callback.empty
          else
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  val orderedIds = visibleEntryIds.filter(selectedEntryIds.contains)
                  val selectedRows = orderedIds.flatMap(id => ReaderEntryModel.entryRowById(entriesForListing, id))
                  val payload = ReaderEntryModel.buildMarkMultiplePayload(orderedIds, readValue)
                  ApiClient.postJson("/rest/entry/markMultiple", payload, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      selEntry.foreach: eid =>
                        if selectedEntryIds.contains(eid) then
                          ReaderPageSync.focusedListingRow =
                            ReaderPageSync.focusedListingRow
                              .filter(row => ReaderEntryModel.entryIdString(row) == eid)
                              .map(row => ReaderEntryModel.withReadState(row, readValue))
                      ctx.hook4.modState: s =>
                        if readValue then
                          val nextEntries = orderedIds.foldLeft(s.entries): (acc, id) =>
                            ReaderEntryModel.updateEntriesReadState(acc, id, readValue = true).orElse(acc)
                          val nextRetained =
                            if readType == "UNREAD" then
                              selectedRows.foldLeft(s.retainedReadRows)(ReaderEntryModel.upsertRetainedReadRow)
                            else s.retainedReadRows
                          EntriesViewState(nextEntries, nextRetained)
                        else
                          val nextRetained = orderedIds.foldLeft(s.retainedReadRows): (acc, id) =>
                            val refRow = selectedRows.find(r => ReaderEntryModel.entryIdString(r) == id)
                            ReaderEntryModel.removeRetainedRow(acc, id, refRow)
                          val nextEntries = orderedIds.foldLeft(s.entries): (acc, id) =>
                            val refRow = selectedRows.find(r => ReaderEntryModel.entryIdString(r) == id)
                            ReaderEntryModel.ensureEntryReadState(acc, id, refRow, readValue = false, order)
                          EntriesViewState(nextEntries, nextRetained)
                      .runNow()
                      if !readValue || readType != "UNREAD" then
                        refreshEntries(clearRetained = false).runNow()
                      refreshTree.runNow()
                      selEntry.foreach: eid =>
                        if selectedEntryIds.contains(eid) then
                          val enc = URIUtils.encodeURIComponent(eid)
                          ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                            case Success(Right(v)) => applyDetailResponse(eid, v)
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
                          refreshListView.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                          else ctx.hook5.setState.value(Some(msg)).runNow()
                        case Failure(_) => ()
                  case Some(fid) =>
                    ApiClient
                      .postJson(
                        "/rest/feed/mark",
                        Obj("id" -> Str(fid), "read" -> Bool(readValue)),
                        Some(c)
                      )
                      .onComplete:
                        case Success(Right(_)) =>
                          refreshListView.runNow()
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
              val fidOpt = o.get("feedId").collect { case Str(s) if s.nonEmpty => s }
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
                            "feedId" -> Str(fid),
                            "starred" -> Bool(!starred)
                          ),
                          Some(c)
                        )
                        .onComplete:
                          case Success(Right(_)) =>
                            val enc = URIUtils.encodeURIComponent(eid)
                            ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                              case Success(Right(v)) => applyDetailResponse(eid, v)
                              case _ => ()
                            refreshEntries(clearRetained = false).runNow()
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
            val c = ctx.hook19.value
            val next = !c.subscriptionCollapsed
            ctx.hook19.setState.value(c.copy(subscriptionCollapsed = next)).runNow()
            persistCollapsed(next).runNow()
          }
        def toggleShortcutsHelp: Callback = ctx.props.onToggleShortcutsHelp
        def toggleSiteIframe: Callback =
          Callback {
            val c = ctx.hook19.value
            ctx.hook19.setState.value(c.copy(showSiteIframe = !c.showSiteIframe)).runNow()
          }
        ReaderPageKeyDispatch.applyShortcut = (action: ReaderShortcutAction) =>
          action match
            case ReaderShortcutAction.None => ()
            case ReaderShortcutAction.NextEntry =>
              val ids = ReaderNavigation.entryIdsFromEntriesJson(entriesForListing.getOrElse(Obj()))
              ReaderNavigation.nextEntryId(ids, selEntry).foreach: id =>
                ReaderPageSync.focusedListingRow = ReaderEntryModel.entryRowById(entriesForListing, id).map(v => read(write(v)))
                setSelEntry(Some(id)).runNow()
            case ReaderShortcutAction.PrevEntry =>
              val ids = ReaderNavigation.entryIdsFromEntriesJson(entriesForListing.getOrElse(Obj()))
              ReaderNavigation.prevEntryId(ids, selEntry).foreach: id =>
                ReaderPageSync.focusedListingRow = ReaderEntryModel.entryRowById(entriesForListing, id).map(v => read(write(v)))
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
                  openArticleUrl(u, ReaderEntryModel.entryIdString(jv)).runNow()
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
                  val rowSnapshot =
                    ReaderEntryModel
                      .entryRowById(entriesForListing, eid)
                      .orElse(entryJv)
                      .orElse(ReaderPageSync.focusedListingRow)
                  ApiClient.postJson("/rest/entry/mark", Obj("id" -> Str(eid), "read" -> Bool(readValue)), Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ReaderPageSync.focusedListingRow =
                        ReaderPageSync.focusedListingRow
                          .filter(row =>
                            ReaderEntryModel.entryIdString(row) == eid ||
                              entryJv.exists(ReaderEntryModel.sameLogicalEntry(row, _))
                          )
                          .map(row => ReaderEntryModel.withReadState(row, readValue))
                      ctx.hook4.modState: s =>
                        if readValue then
                          val nextEntries =
                            ReaderEntryModel.updateEntriesReadState(s.entries, eid, readValue = true).orElse(s.entries)
                          val nextRetained =
                            if readType == "UNREAD" then
                              rowSnapshot.fold(s.retainedReadRows)(r =>
                                ReaderEntryModel.upsertRetainedReadRow(s.retainedReadRows, r)
                              )
                            else s.retainedReadRows
                          EntriesViewState(nextEntries, nextRetained)
                        else
                          val nextRetained = ReaderEntryModel.removeRetainedRow(s.retainedReadRows, eid, rowSnapshot)
                          val nextEntries =
                            ReaderEntryModel.ensureEntryReadState(s.entries, eid, rowSnapshot, readValue = false, order)
                          EntriesViewState(nextEntries, nextRetained)
                      .runNow()
                      if !readValue || readType != "UNREAD" then
                        refreshEntries(clearRetained = false).runNow()
                      refreshTree.runNow()
                      val enc = URIUtils.encodeURIComponent(eid)
                      ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                        case Success(Right(v)) => applyDetailResponse(eid, v)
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
                  ctx.hook14.setState.value(true).runNow()
                  ApiClient.getIgnoreBody(s"/rest/feed/refresh?id=${URIUtils.encodeURIComponent(fid)}", Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ctx.hook14.setState.value(false).runNow()
                      refreshListView.runNow()
                    case Success(Left(msg)) =>
                      ctx.hook14.setState.value(false).runNow()
                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                      else ctx.hook5.setState.value(Some(msg)).runNow()
                    case Failure(_) =>
                      ctx.hook14.setState.value(false).runNow()
            }
        def refreshAllFeeds: Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                ctx.hook15.setState.value(true).runNow()
                ApiClient.getIgnoreBody("/rest/feed/refreshAll", Some(c)).onComplete:
                  case Success(Right(_)) =>
                    ctx.hook15.setState.value(false).runNow()
                    refreshListView.runNow()
                  case Success(Left(msg)) =>
                    ctx.hook15.setState.value(false).runNow()
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState.value(Some(msg)).runNow()
                  case Failure(ex) =>
                    ctx.hook15.setState.value(false).runNow()
                    ctx.hook5.setState.value(Some(ex.getMessage)).runNow()
          }
        def openArticleUrl(url: String, entryId: String): Callback =
          Callback {
            creds match
              case None => dom.window.open(url, "_blank", "noopener,noreferrer")
              case Some(c) =>
                val rowSnapshot =
                  ReaderEntryModel
                    .entryRowById(entriesForListing, entryId)
                    .orElse(entryJv)
                    .orElse(ReaderPageSync.focusedListingRow)
                val mark = Obj("id" -> Str(entryId), "read" -> true)
                ApiClient.postJson("/rest/entry/mark", mark, Some(c)).onComplete:
                  case Success(Right(_)) =>
                    ReaderPageSync.focusedListingRow =
                      ReaderPageSync.focusedListingRow
                        .filter(row => ReaderEntryModel.entryIdString(row) == entryId)
                        .map(row => ReaderEntryModel.withReadState(row, readValue = true))
                    ctx.hook4.modState: s =>
                      val nextEntries =
                        ReaderEntryModel.updateEntriesReadState(s.entries, entryId, readValue = true).orElse(s.entries)
                      val nextRetained =
                        if readType == "UNREAD" then
                          rowSnapshot.fold(s.retainedReadRows)(r =>
                            ReaderEntryModel.upsertRetainedReadRow(s.retainedReadRows, r)
                          )
                        else s.retainedReadRows
                      EntriesViewState(nextEntries, nextRetained)
                    .runNow()
                    if readType != "UNREAD" then
                      refreshEntries(clearRetained = false).runNow()
                    refreshTree.runNow()
                    if selEntry.contains(entryId) then
                      val enc = URIUtils.encodeURIComponent(entryId)
                      ApiClient.getJson(s"/rest/entry/get?id=$enc", Some(c)).onComplete:
                        case Success(Right(v)) => applyDetailResponse(entryId, v)
                        case _ => ()
                    dom.window.open(url, "_blank", "noopener,noreferrer")
                  case _ =>
                    dom.window.open(url, "_blank", "noopener,noreferrer")
          }
        def startSubscriptionResizeFrom(startX: Double): Callback =
          Callback {
            val startWidth = effectiveSubscriptionPanePx
            val maxWidth =
              ReaderLayoutModel.clamp(
                viewportWidth - effectiveListingPanePx - ReaderLayoutModel.minPreviewWidthFor(layoutMode) - 48,
                ReaderLayoutModel.minSubscriptionPaneWidth,
                ReaderLayoutModel.maxSubscriptionPaneWidth
              )
            val moveHandler: js.Function1[dom.MouseEvent, Unit] =
              (me: dom.MouseEvent) =>
                val next = startWidth + (me.clientX - startX).toInt
                ctx.hook12.setState
                  .value(ReaderLayoutModel.clamp(next, ReaderLayoutModel.minSubscriptionPaneWidth, maxWidth))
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
              viewportWidth - effectiveSubscriptionPanePx - ReaderLayoutModel.minPreviewWidthFor(layoutMode) - 48
            val maxListingWidth = ReaderLayoutModel.clamp(rightLimitFromViewport, ReaderLayoutModel.minListingPaneWidth, ReaderLayoutModel.maxListingPaneWidth)
            val moveHandler: js.Function1[dom.MouseEvent, Unit] =
              (me: dom.MouseEvent) =>
                val next = startWidth + (me.clientX - startX).toInt
                ctx.hook13.setState
                  .value(ReaderLayoutModel.clamp(next, ReaderLayoutModel.minListingPaneWidth, maxListingWidth))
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
            val c = ctx.hook19.value
            ctx.hook19.setState.value(c.copy(subscriptionCollapsed = false)).runNow()
            persistCollapsed(false).runNow()
          }
        def postCategoryCollapse(categoryId: String, serverExpanded: Boolean): Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                val body = Obj("id" -> Str(categoryId), "collapse" -> Bool(serverExpanded))
                ApiClient.postJson("/rest/category/collapse", body, Some(c)).onComplete:
                  case Success(Right(_)) => refreshTree.runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState.value(Some(msg)).runNow()
                  case Failure(_) => ()
          }
        def categoryHeaderClick(
            categoryId: String,
            serverExpanded: Boolean
        ): ReactMouseEventFrom[dom.html.Element] => Callback =
          (e: ReactMouseEventFrom[dom.html.Element]) =>
            Callback(e.stopPropagation()) >> postCategoryCollapse(categoryId, serverExpanded)
        def feedRowVdom(fr: CategoryTreeParse.FeedRow, depthPx: Int) =
          val isSelected = selFeed.contains(fr.id)
          val countClass =
            if fr.unread == 0 then "press-sidebar-count is-zero"
            else "press-sidebar-count"
          <.div(
            ^.key := s"feed-${fr.id}",
            ^.className := (if isSelected then "press-sidebar-item is-selected" else "press-sidebar-item"),
            ^.paddingLeft := s"${depthPx}px",
            ^.onClick --> setSel(Some(fr.id)),
            <.span(
              ^.className := "press-sidebar-label",
              ReaderEntryModel.subscriptionFaviconUrl(fr.feedUrl).fold[TagMod](EmptyVdom): icon =>
                <.img(
                  ^.src := icon,
                  ^.className := "press-sidebar-favicon",
                  ^.alt := ""
                ),
              fr.title
            ),
            <.span(
              ^.className := countClass,
              fr.unread.toString
            )
          )
        def categoryBlock(cat: CategoryTreeParse.SubscriptionPaneCategory, depth: Int): TagMod =
          val headerPad = 6 + depth * 12
          val feedPad = 14 + depth * 12
          val countClass =
            if cat.subtreeUnread == 0 then "press-sidebar-count is-zero"
            else "press-sidebar-count"
          TagMod(
            <.div(
              ^.key := s"cat-${cat.id}",
              ^.className := "press-sidebar-folder",
              ^.paddingLeft := s"${headerPad}px",
              ^.onClick ==> categoryHeaderClick(cat.id, cat.serverExpanded),
              <.span(
                ^.className := "press-sidebar-disclosure",
                if cat.displayExpanded then "▾" else "▸"
              ),
              <.span(
                ^.className := "press-sidebar-label",
                cat.name
              ),
              <.span(
                ^.className := countClass,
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
        val isCompact = layoutMode == ReaderLayoutModel.LayoutMode.Compact
        <.div(
          ^.className := "press-reader-root",
          if effectiveCollapsed then EmptyVdom
          else
            <.aside(
              ^.className := "press-sidebar",
              ^.width := s"${effectiveSubscriptionPanePx}px",
              <.div(
                ^.className := "press-sidebar-header",
                <.span(^.className := "press-sidebar-title", "Subscriptions"),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm press-btn-subtle",
                  ^.onClick --> toggleSubscriptionCollapsed,
                  "Hide"
                )
              ),
              <.input(
                ^.`type` := "search",
                ^.className := "press-search-input press-sidebar-search",
                ^.placeholder := "Search subscriptions",
                ^.value := subscriptionSearch,
                ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                  ctx.hook10.setState.value(e.target.value)
                )
              ),
              <.div(
                ^.className := (
                  if selFeed.isEmpty then "press-sidebar-item press-sidebar-item-all is-selected"
                  else "press-sidebar-item press-sidebar-item-all"
                ),
                ^.onClick --> setSel(None),
                <.span(^.className := "press-sidebar-label", s"$treeRootDisplayName feeds")
              ),
              <.div(
                ^.className := "press-sidebar-scroll",
                TagMod(
                  (rootFeeds.map(f => feedRowVdom(f, 8)) ++ topCategories.map(c => categoryBlock(c, 0)))*
                )
              ),
              <.div(
                ^.className := "press-sidebar-footer",
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm press-btn-full",
                  ^.onClick --> markCategoryScope(true),
                  "Mark all read"
                ),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm press-btn-full",
                  ^.onClick --> markCategoryScope(false),
                  "Mark all unread"
                ),
                if selFeed.isEmpty then
                  <.p(^.className := "press-sidebar-footer-note", "Applies to all feeds or current subscription.")
                else
                  TagMod(
                    <.button(
                      ^.`type` := "button",
                      ^.className := "press-btn press-btn-sm press-btn-full",
                      ^.disabled := feedRefreshInProgress || refreshAllInProgress,
                      ^.onClick --> refreshSelectedFeed,
                      "Refresh feed"
                    ),
                    IndeterminateRefreshProgress.when(feedRefreshInProgress)
                  ),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm press-btn-full",
                  ^.disabled := refreshAllInProgress || feedRefreshInProgress,
                  ^.onClick --> refreshAllFeeds,
                  "Refresh all feeds"
                ),
                IndeterminateRefreshProgress.when(refreshAllInProgress),
                <.p(
                  ^.className := "press-sidebar-manage-link",
                  <.a(^.href := "#/subscriptions", "Manage subscriptions…")
                )
              )
            ),
          if effectiveCollapsed then EmptyVdom
          else
            <.div(
              ^.className := "press-resizer",
              ^.onMouseDown ==> ((e: japgolly.scalajs.react.ReactMouseEventFrom[dom.html.Element]) =>
                Callback(e.preventDefault()) >> startSubscriptionResizeFrom(e.clientX)
              )
            ),
          <.main(
            ^.className := "press-main",
            ^.flexDirection := (if isCompact then "column" else "row"),
            if effectiveCollapsed then
              <.div(
                ^.className := (if isCompact then "press-collapsed-feeds-bar is-compact" else "press-collapsed-feeds-bar"),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm",
                  ^.onClick --> expandSubscriptionSidebar,
                  "Feeds"
                )
              )
            else EmptyVdom,
            <.div(
              ^.className := (if isCompact then "press-timeline is-compact" else "press-timeline"),
              ^.width := (if isCompact then "100%" else s"${effectiveListingPanePx}px"),
              ^.flexShrink := (if isCompact then "1" else "0"),
              ^.height := (if isCompact then "45%" else "auto"),
              err.fold[TagMod](EmptyVdom)(m =>
                <.div(
                  ^.className := "press-timeline-error-wrap",
                  <.p(^.className := "press-alert press-alert-error", m)
                )
              ),
              <.div(
                ^.className := "press-timeline-toolbar",
                <.div(
                  ^.className := "press-segmented press-segmented-compact",
                  ^.role := "group",
                  ^.aria.label := "Entry read filter",
                  <.button(
                    ^.`type` := "button",
                    ^.className := (if readType == "ALL" then "press-segmented-btn is-active" else "press-segmented-btn"),
                    ^.onClick --> setRead("ALL"),
                    "All"
                  ),
                  <.button(
                    ^.`type` := "button",
                    ^.className := (if readType == "UNREAD" then "press-segmented-btn is-active" else "press-segmented-btn"),
                    ^.onClick --> setRead("UNREAD"),
                    "Unread"
                  ),
                  <.button(
                    ^.`type` := "button",
                    ^.className := (if readType == "READ" then "press-segmented-btn is-active" else "press-segmented-btn"),
                    ^.onClick --> setRead("READ"),
                    "Read"
                  )
                ),
                <.div(
                  ^.className := "press-segmented press-segmented-compact",
                  ^.role := "group",
                  ^.aria.label := "Entry sort order",
                  <.button(
                    ^.`type` := "button",
                    ^.className := (if order == "DESC" then "press-segmented-btn is-active" else "press-segmented-btn"),
                    ^.onClick --> setOrder("DESC"),
                    "Newest"
                  ),
                  <.button(
                    ^.`type` := "button",
                    ^.className := (if order == "ASC" then "press-segmented-btn is-active" else "press-segmented-btn"),
                    ^.onClick --> setOrder("ASC"),
                    "Oldest"
                  )
                ),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm press-timeline-refresh",
                  ^.title := "Refresh post list",
                  ^.onClick --> refreshListView,
                  "Refresh"
                )
              ),
              if shortcutsHelpOpen then
                <.div(
                  ^.className := "press-timeline-error-wrap",
                  <.div(
                    ^.className := "press-shortcuts-banner",
                    <.p(
                      "j/k next or previous · m read/unread · s star · v open original · Shift+A mark all read · h hide or show feeds"
                    )
                  )
                )
              else EmptyVdom,
              <.div(
                ^.className := "press-timeline-list",
                ^.onScroll ==> ((e: japgolly.scalajs.react.ReactUIEventFrom[dom.html.Element]) =>
                  Callback {
                    val el = e.currentTarget
                    val remainingPx = el.scrollHeight - el.scrollTop - el.clientHeight
                    if remainingPx <= 220 then loadMoreEntries.runNow()
                  }
                ),
                entriesForListing.fold[TagMod](<.p(^.className := "press-timeline-empty", "Loading…")): jv =>
                  val entries: Arr = jv.obj.get("entries") match
                    case Some(a: Arr) => a
                    case _ => Arr()
                  val entryList = entries.value.toList
                  if entryList.isEmpty then <.p(^.className := "press-timeline-empty", "No posts in this view.")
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
                              val rowClasses = List(
                                Some("press-entry-row"),
                                Option.when(rowFocused)("is-focused"),
                                Option.when(rowSelected)("is-selected"),
                                Option.when(read)("is-read")
                              ).flatten.mkString(" ")
                              <.div(
                                ^.key := id,
                                ^.className := rowClasses,
                                ^.onClick --> focusRow(id, ev),
                                <.div(
                                  ^.className := "press-entry-top",
                                  <.input(
                                    ^.`type` := "checkbox",
                                    ^.className := "press-entry-checkbox",
                                    ^.checked := rowSelected,
                                    ^.onClick ==> ((e: ReactMouseEventFrom[dom.html.Input]) =>
                                      Callback(e.stopPropagation()) >>
                                        toggleRowSelection(id, e.shiftKey, focusAfterToggle = false, focusedRow = None)
                                    )
                                  ),
                                  <.span(
                                    ^.className := (if read then "press-unread-dot is-read" else "press-unread-dot"),
                                    ^.aria.hidden := true
                                  ),
                                  if starred then <.span(^.className := "press-star-icon", "★")
                                  else EmptyVdom,
                                  <.span(
                                    ^.className := (if read then "press-entry-title is-read" else "press-entry-title"),
                                    title
                                  )
                                ),
                                <.div(
                                  ^.className := "press-entry-meta",
                                  <.span(^.className := "press-entry-feed", feedName.getOrElse("")),
                                  <.span(^.className := "press-entry-date", published)
                                )
                              )
                          .toIndexedSeq*
                      ),
                      EmptyVdom
                    )
              ),
              <.div(
                ^.className := "press-timeline-footer",
                <.span(
                  ^.className := "press-timeline-selected-count",
                  s"Selected: ${selectedEntryIds.size}"
                ),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm",
                  ^.disabled := selectedEntryIds.isEmpty,
                  ^.onClick --> markMultiple(true),
                  "Mark Read"
                ),
                <.button(
                  ^.`type` := "button",
                  ^.className := "press-btn press-btn-sm",
                  ^.disabled := selectedEntryIds.isEmpty,
                  ^.onClick --> markMultiple(false),
                  "Mark Unread"
                )
              )
            ),
            if showListingResizer then
              <.div(
                ^.className := "press-resizer",
                ^.onMouseDown ==> ((e: japgolly.scalajs.react.ReactMouseEventFrom[dom.html.Element]) =>
                  Callback(e.preventDefault()) >> startListingResizeFrom(e.clientX)
                )
              )
            else EmptyVdom,
            <.div(
              ^.className := "press-detail",
              ^.height := (if isCompact then "55%" else "auto"),
              entryJv.fold[TagMod](
                <.p(^.className := "press-empty-state", "Select an article to read.")
              ): dj =>
                val o = dj.obj
                val title = o.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                val feedName = o.get("feedName").collect { case Str(s) if s.nonEmpty => s }
                val author = o.get("author").collect { case Str(s) if s.nonEmpty => s }
                val published = formatPublished(o.get("published").collect { case Num(n) => n.toLong })
                val url = o.get("url").collect { case Str(s) => s }
                val content = o.get("content").collect { case Str(s) => s }.getOrElse("")
                val maxChars = if fullArticle then 10_000_000 else settings.previewMaxChars
                val previewTextOnly = ReaderEntryModel.truncateText(ReaderEntryModel.stripHtmlToText(content), maxChars)
                val previewHtml = ReaderEntryModel.truncateText(content, maxChars)
                val selectedRead = o.get("read").exists(_.bool)
                val starred = o.get("starred").exists(_.bool)
                val eid = ReaderEntryModel.entryIdString(dj)
                <.article(
                  ^.className := "press-article-container",
                  <.header(
                    ^.className := "press-article-header",
                    <.div(
                      ^.className := "press-article-eyebrow",
                      feedName.fold[TagMod](EmptyVdom)(fn => <.span(^.className := "press-article-feed-name", fn)),
                      author.fold[TagMod](EmptyVdom)(a =>
                        <.span(if feedName.isDefined then s"· $a" else a)
                      ),
                      <.span(
                        ^.className := "press-article-date",
                        if feedName.isDefined || author.isDefined then s"· $published" else published
                      ),
                      if selectedRead then <.span(^.className := "press-article-status is-read", "read")
                      else <.span(^.className := "press-article-status is-unread", "unread")
                    ),
                    <.h2(^.className := "press-article-title", title),
                    <.div(
                      ^.className := "press-article-actions",
                      ^.flexWrap := (if layoutMode == ReaderLayoutModel.LayoutMode.Wide then "nowrap" else "wrap"),
                      <.button(
                        ^.`type` := "button",
                        ^.className := "press-btn press-btn-sm",
                        ^.onClick --> markSelected(true),
                        "Mark read"
                      ),
                      <.button(
                        ^.`type` := "button",
                        ^.className := "press-btn press-btn-sm",
                        ^.onClick --> markSelected(false),
                        "Mark unread"
                      ),
                      <.button(
                        ^.`type` := "button",
                        ^.className := "press-btn press-btn-sm",
                        ^.onClick --> toggleStar,
                        if starred then TagMod(<.span(^.className := "press-star-icon", "★"), "Unstar")
                        else "Star"
                      ),
                      url.fold[TagMod](EmptyVdom): u =>
                        <.a(
                          ^.className := "press-btn press-btn-sm press-article-original-link",
                          ^.href := "#",
                          ^.onClick ==> ((e: japgolly.scalajs.react.ReactEvent) =>
                            Callback(e.preventDefault()) >> openArticleUrl(u, eid)
                          ),
                          "Open original in new tab →"
                        )
                    ),
                    <.div(
                      ^.className := "press-article-toggles",
                      <.label(
                        ^.className := "press-checkbox-label",
                        <.input(
                          ^.`type` := "checkbox",
                          ^.checked := fullArticle,
                          ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                            Callback {
                              val checked = e.target.checked
                              val c = ctx.hook19.value
                              ctx.hook19.setState.value(c.copy(fullArticle = checked)).runNow()
                              Option(dom.window.localStorage).foreach: ls =>
                                ls.setItem(fullArticleStorageKey, if checked then "1" else "0")
                            }
                          )
                        ),
                        "Full article (no truncation)"
                      ),
                      url.fold[TagMod](EmptyVdom): _ =>
                        <.button(
                          ^.`type` := "button",
                          ^.className := "press-btn press-btn-sm press-btn-subtle",
                          ^.onClick --> toggleSiteIframe,
                          if showSiteIframe then "Hide embedded site view"
                          else "View on site (embedded, may be blocked)"
                        )
                    )
                  ),
                  url.fold[TagMod](EmptyVdom): u =>
                    if showSiteIframe then
                      <.iframe(
                        ^.className := "press-article-iframe",
                        ^.title := "Embedded origin (prefer Open original for untrusted sites)",
                        ^.src := u
                      )
                    else EmptyVdom
                  ,
                  // TODO(security): sanitize RSS HTML previews before rendering (e.g., server-side or DOMPurify).
                  if settings.previewIncludeImages then
                    <.div(^.className := "press-article-body", ^.dangerouslySetInnerHtml := previewHtml)
                  else
                    <.pre(
                      ^.className := "press-article-plain",
                      previewTextOnly
                    ),
                  <.p(
                    ^.className := "press-article-footnote",
                    if fullArticle then
                      "Full article shown. Auto-mark after " + settings.dwellSeconds.toString + "s or when opening the link."
                    else
                      s"Preview max ${settings.previewMaxChars} chars (toggle full article above). Auto-mark after ${settings.dwellSeconds}s or when opening the link."
                  )
                )
            )
          )
        )
