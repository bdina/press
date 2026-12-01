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
    @volatile var selFeed: Option[Long] = None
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

  private object ReaderPageKeyDispatch:
    @volatile var applyShortcut: ReaderShortcutAction => Unit = _ => ()

  val component =
    ScalaFn
      .withHooks[ReaderProps]
      .useState(Option.empty[Value])
      .useState(Option.empty[Long])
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
            Session.load() match
              case None => ()
              case Some(c) =>
                ApiClient.issueUiEventsToken(Some(c)).onComplete:
                  case Success(Right(token)) =>
                    ApiClient.openUiEvents(
                      token,
                      onMessage = raw =>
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
                        ReaderRealtimeSync.closeHandle = Some(handle)
                  case Success(Left(_)) =>
                    ReaderRealtimeSync.clearReconnect()
                    val rh = dom.window.setTimeout(() => connectSse(), ReaderRealtimeModel.sseReconnectAfterTokenMs)
                    ReaderRealtimeSync.reconnectHandle = Some(rh)
                  case Failure(_) =>
                    ReaderRealtimeSync.clearReconnect()
                    val rh = dom.window.setTimeout(() => connectSse(), ReaderRealtimeModel.sseReconnectAfterTokenMs)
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
        def setSel(f: Option[Long]): Callback =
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
                        Obj("id" -> Str(fid.toString), "read" -> Bool(readValue)),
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
                  ApiClient.getIgnoreBody(s"/rest/feed/refresh?id=$fid", Some(c)).onComplete:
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
              ReaderEntryModel.subscriptionFaviconUrl(fr.feedUrl).fold[TagMod](EmptyVdom): icon =>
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
            ^.flexDirection := (if layoutMode == ReaderLayoutModel.LayoutMode.Compact then "column" else "row"),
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
              ^.width := (if layoutMode == ReaderLayoutModel.LayoutMode.Compact then "100%" else s"${effectiveListingPanePx}px"),
              ^.flexShrink := (if layoutMode == ReaderLayoutModel.LayoutMode.Compact then "1" else "0"),
              ^.display := "flex",
              ^.flexDirection := "column",
              ^.minWidth := "0",
              ^.minHeight := "0",
              ^.height := (if layoutMode == ReaderLayoutModel.LayoutMode.Compact then "45%" else "auto"),
              ^.borderRight := "1px solid #e0e0e0",
              ^.borderBottom := (if layoutMode == ReaderLayoutModel.LayoutMode.Compact then "1px solid #e0e0e0" else "none"),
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
                <.button(
                  ^.marginLeft := "0.3rem",
                  ^.flexShrink := "0",
                  ^.title := "Refresh post list",
                  ^.onClick --> refreshListView,
                  "Refresh"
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
                                ^.onClick --> focusRow(id, ev),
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
              ),
              <.div(
                ^.flexShrink := "0",
                ^.marginTop := "0.5rem",
                ^.display := "flex",
                ^.alignItems := "center",
                ^.columnGap := "0.35rem",
                ^.minWidth := "0",
                ^.flexWrap := "wrap",
                <.span(
                  ^.flexShrink := "0",
                  ^.fontSize := "0.85rem",
                  s"Selected: ${selectedEntryIds.size}"
                ),
                <.button(
                  ^.flex := "0 1 auto",
                  ^.disabled := selectedEntryIds.isEmpty,
                  ^.onClick --> markMultiple(true),
                  "Mark Read"
                ),
                <.button(
                  ^.flex := "0 1 auto",
                  ^.disabled := selectedEntryIds.isEmpty,
                  ^.onClick --> markMultiple(false),
                  "Mark Unread"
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
              ^.height := (if layoutMode == ReaderLayoutModel.LayoutMode.Compact then "55%" else "auto"),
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
                val previewTextOnly = ReaderEntryModel.truncateText(ReaderEntryModel.stripHtmlToText(content), maxChars)
                val previewHtml = ReaderEntryModel.truncateText(content, maxChars)
                val selectedRead = o.get("read").exists(_.bool)
                val starred = o.get("starred").exists(_.bool)
                val eid = ReaderEntryModel.entryIdString(dj)
                <.div(
                  <.h2(^.fontSize := "1.15rem", ^.marginTop := "0", title),
                  <.div(
                    ^.display := "flex",
                    ^.alignItems := "center",
                    ^.columnGap := "0.35rem",
                    ^.flexWrap := (if layoutMode == ReaderLayoutModel.LayoutMode.Wide then "nowrap" else "wrap"),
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
                            val c = ctx.hook19.value
                            ctx.hook19.setState.value(c.copy(fullArticle = checked)).runNow()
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
