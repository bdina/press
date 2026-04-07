package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import press.frontend.ApiClient
import press.frontend.CategoryTreeParse
import press.frontend.Session
import press.frontend.components.IndeterminateRefreshProgress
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

  private final case class FeedRow(id: Long, label: String, unread: Int, feedUrl: String)

  private given Reusability[(Option[Long], String, String)] =
    Reusability.by((t: (Option[Long], String, String)) => (t._1.map(_.toString).getOrElse(""), t._2, t._3))

  private def creds: Option[(String, String)] = Session.load()

  private def entriesPath(sel: Option[Long], readType: String, order: String): String =
    val rt = readType
    val ord = order
    sel match
      case None =>
        s"/rest/category/entries?id=all&readType=$rt&order=$ord&offset=0&limit=50&includeContent=false"
      case Some(id) =>
        s"/rest/feed/entries?id=$id&readType=$rt&order=$ord&offset=0&limit=50&includeContent=false"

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

  private[pages] def settingsFrom(v: Value): ReaderSettings =
    val o = v.obj
    val dwell = o.get("previewAutoReadDelaySeconds").collect { case Num(n) => n.toInt }.getOrElse(2).max(1)
    val maxChars = o.get("previewMaxChars").collect { case Num(n) => n.toInt }.getOrElse(2000).max(100)
    val includeImages = o.get("previewIncludeImages").collect { case Bool(b) => b }.getOrElse(true)
    ReaderSettings(dwell, maxChars, includeImages)

  private def iconFromFeedUrl(feedUrl: String): Option[String] =
    Try:
      val u = new dom.URL(feedUrl)
      s"${u.protocol}//${u.host}/favicon.ico"
    .toOption.filter(_.nonEmpty)

  private def parseFeedRows(v: Value, filter: String): List[FeedRow] =
    val q = filter.trim.toLowerCase
    CategoryTreeParse
      .feedsFromTree(v)
      .map(fr => FeedRow(fr.id, fr.title, fr.unread, fr.feedUrl))
      .filter(r => q.isEmpty || r.label.toLowerCase.contains(q))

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

  private def clamp(value: Int, min: Int, max: Int): Int =
    math.max(min, math.min(max, value))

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
    @volatile var readType: String = "UNREAD"
    @volatile var order: String = "DESC"
    @volatile var pollHandle: Option[Int] = None
    def updateKeys(sf: Option[Long], rt: String, o: String): Unit =
      selFeed = sf
      readType = rt
      order = o
    def clearPoll(): Unit =
      pollHandle.foreach(dom.window.clearInterval)
      pollHandle = None

  val component =
    ScalaFn
      .withHooks[ReaderProps]
      .useState(Option.empty[Value])
      .useState(Option.empty[Long])
      .useState("UNREAD")
      .useState(Option.empty[Value])
      .useState(Option.empty[String])
      .useState(Option.empty[String])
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
                val path =
                  entriesPath(ReaderPageSync.selFeed, ReaderPageSync.readType, ReaderPageSync.order)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) => ctx.hook4.setState(Some(v)).runNow()
                  case Success(Left(msg)) => onErr(msg)
                  case Failure(_) => ()
          val visHandler: js.Function1[dom.Event, Unit] =
            (_: dom.Event) =>
              if dom.document.visibilityState == "visible" then runSync()
          dom.document.addEventListener("visibilitychange", visHandler)
          ReaderPageSync.clearPoll()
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
      .useEffectWithDepsBy(ctx => (ctx.hook2.value, ctx.hook3.value, ctx.hook9.value)) { ctx => key =>
        Callback {
          clearDwellTimer(ctx.hook8.value)
          ctx.hook8.setState.value(None).runNow()
          ctx.hook6.setState.value(None).runNow()
          ctx.hook7.setState.value(None).runNow()
          creds match
            case None => ()
            case Some(c) =>
              val path = entriesPath(key._1, key._2, key._3)
              ApiClient.getJson(path, Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook4.setState(Some(v)).runNow()
                case Success(Left(msg)) =>
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                  else ctx.hook5.setState(Some(msg)).runNow()
                case Failure(_) => ()
        }
      }
      .useEffectWithDepsBy(ctx => ctx.hook6.value.getOrElse("")) { ctx => selKey =>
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
                                  if ctx.hook6.value.contains(eid) then
                                    val mark = Obj("id" -> Str(eid), "read" -> true)
                                    ApiClient.postJson("/rest/entry/mark", mark, Some(c2)).onComplete:
                                      case Success(Right(_)) =>
                                        val path = entriesPath(ctx.hook2.value, ctx.hook3.value, ctx.hook9.value)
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
      .render: ctx =>
        val props = ctx.props
        val treeJv = ctx.hook1.value
        val selFeed = ctx.hook2.value
        val readType = ctx.hook3.value
        val entriesJv = ctx.hook4.value
        val err = ctx.hook5.value
        val selEntry = ctx.hook6.value
        val entryJv = ctx.hook7.value
        val order = ctx.hook9.value
        ReaderPageSync.updateKeys(selFeed, readType, order)
        val subscriptionSearch = ctx.hook10.value
        val postSearch = ctx.hook11.value.trim.toLowerCase
        val settings = ctx.hook12.value
        val subscriptionPanePx = ctx.hook13.value
        val listingPanePx = ctx.hook14.value
        val feedRefreshInProgress = ctx.hook15.value
        val refreshAllInProgress = ctx.hook16.value
        val viewportWidth = dom.window.innerWidth.toInt
        val maxSubscriptionFromViewport =
          math.max(minSubscriptionPanePx, viewportWidth - listingPanePx - minPreviewPanePx - 48)
        val effectiveSubscriptionPanePx = clamp(subscriptionPanePx, minSubscriptionPanePx, maxSubscriptionFromViewport)
        val maxListingFromViewport =
          math.max(minListingPanePx, viewportWidth - effectiveSubscriptionPanePx - minPreviewPanePx - 48)
        val effectiveListingPanePx = clamp(listingPanePx, minListingPanePx, maxListingFromViewport)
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
        def setSelEntry(id: Option[String]): Callback = ctx.hook6.setState.value(id)
        def setOrder(v: String): Callback = ctx.hook9.setState.value(v) >> ctx.hook6.setState.value(None)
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
                val path = entriesPath(selFeed, readType, order)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook4.setState(Some(v)).runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState(Some(msg)).runNow()
                  case Failure(_) => ()
          }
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
        def markSelectedFeed(readValue: Boolean): Callback =
          selFeed.fold(Callback.empty): fid =>
            Callback {
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJson("/rest/feed/mark", Obj("id" -> Str(fid.toString), "read" -> Bool(readValue)), Some(c)).onComplete:
                    case Success(Right(_)) =>
                      refreshEntries.runNow()
                      refreshTree.runNow()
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
            val maxWidth = clamp(maxSubscriptionFromViewport, minSubscriptionPanePx, maxSubscriptionPanePx)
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
            val rightLimitFromViewport = viewportWidth - effectiveSubscriptionPanePx - minPreviewPanePx - 48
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
        val feedRows = treeJv.map(v => parseFeedRows(v, subscriptionSearch)).getOrElse(Nil)
        <.div(
          ^.display := "flex",
          ^.height := "100%",
          ^.minHeight := "0",
          ^.overflow := "hidden",
          ^.fontFamily := "system-ui, sans-serif",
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
            <.div(^.marginBottom := "0.35rem", <.strong("Subscriptions")),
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
              if selFeed.isEmpty then <.strong("All feeds") else "All feeds"
            ),
            <.div(
              ^.flex := "1",
              ^.minHeight := "0",
              ^.overflowY := "auto",
              ^.overflowX := "hidden",
              TagMod(
                feedRows.map: row =>
                  <.div(
                    ^.key := row.id.toString,
                    ^.boxSizing := "border-box",
                    ^.textAlign := "left",
                    ^.margin := "0.1rem 0",
                    ^.padding := "0.25rem 0.35rem",
                    ^.borderRadius := "4px",
                    ^.cursor := "pointer",
                    ^.display := "flex",
                    ^.alignItems := "center",
                    ^.justifyContent := "space-between",
                    ^.backgroundColor := (if selFeed.contains(row.id) then "#f0f7ff" else "transparent"),
                    ^.onClick --> setSel(Some(row.id)),
                    <.span(
                      ^.display := "flex",
                      ^.alignItems := "center",
                    ^.flex := "1",
                    ^.minWidth := "0",
                    ^.overflow := "hidden",
                    ^.whiteSpace := "nowrap",
                    ^.textOverflow := "ellipsis",
                      iconFromFeedUrl(row.feedUrl).fold[TagMod](EmptyVdom): icon =>
                        <.img(
                          ^.src := icon,
                          ^.width := "14px",
                          ^.height := "14px",
                          ^.marginRight := "0.35rem"
                        ),
                      row.label
                    ),
                    <.span(
                      ^.color := "#555",
                      ^.flexShrink := "0",
                      ^.marginLeft := "0.4rem",
                      row.unread.toString
                    )
                  )
                .toIndexedSeq*
              )
            ),
            <.hr(),
            <.div(
              if selFeed.isEmpty then
                <.p(^.fontSize := "0.8rem", ^.color := "#666", "Select a subscription to use feed actions.")
              else
                TagMod(
                  <.button(^.width := "100%", ^.marginBottom := "0.2rem", ^.onClick --> markSelectedFeed(true), "Mark all read"),
                  <.button(^.width := "100%", ^.marginBottom := "0.2rem", ^.onClick --> markSelectedFeed(false), "Mark all unread"),
                  <.button(
                    ^.width := "100%",
                    ^.disabled := feedRefreshInProgress || refreshAllInProgress,
                    ^.onClick --> refreshSelectedFeed,
                    "refresh feed"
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
            ^.flexDirection := "row",
            ^.minWidth := "0",
            ^.minHeight := "0",
            ^.overflow := "hidden",
            ^.padding := "0.75rem",
            <.div(
              ^.width := s"${effectiveListingPanePx}px",
              ^.flexShrink := "0",
              ^.display := "flex",
              ^.flexDirection := "column",
              ^.minWidth := "0",
              ^.minHeight := "0",
              ^.borderRight := "1px solid #e0e0e0",
              ^.paddingRight := "0.75rem",
              err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
              <.div(
                ^.flexShrink := "0",
                ^.marginBottom := "0.5rem",
                <.span("Show: "),
                <.button(
                  ^.marginRight := "0.25rem",
                  ^.onClick --> setRead("ALL"),
                  if readType == "ALL" then <.strong("All") else "All"
                ),
                <.button(
                  ^.marginRight := "0.25rem",
                  ^.onClick --> setRead("UNREAD"),
                  if readType == "UNREAD" then <.strong("Unread") else "Unread"
                ),
                <.button(
                  ^.onClick --> setRead("READ"),
                  if readType == "READ" then <.strong("Read") else "Read"
                ),
                <.span(^.marginLeft := "0.75rem", "Order: "),
                <.button(^.marginRight := "0.25rem", ^.onClick --> setOrder("DESC"), if order == "DESC" then <.strong("Newest") else "Newest"),
                <.button(^.onClick --> setOrder("ASC"), if order == "ASC" then <.strong("Oldest") else "Oldest"),
                <.input(
                  ^.`type` := "text",
                  ^.placeholder := "Search posts",
                  ^.marginLeft := "0.5rem",
                  ^.value := ctx.hook11.value,
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook11.setState.value(e.target.value)
                  )
                )
              ),
              <.div(
                ^.flex := "1",
                ^.minHeight := "0",
                ^.overflowY := "auto",
                entriesJv.fold[TagMod](<.p("Loading…")): jv =>
                  val entries: Arr = jv.obj.get("entries") match
                    case Some(a: Arr) => a
                    case _ => Arr()
                  val filtered = entries.value.toList
                    .filter: ev =>
                      val title = ev.obj.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                      postSearch.isEmpty || title.toLowerCase.contains(postSearch)
                  if filtered.isEmpty then <.p(^.color := "#666", "No posts match the current filter.")
                  else
                    <.div(
                      filtered
                      .flatMap: ev =>
                        val eo = ev.obj
                        val idOpt = eo.get("id") flatMap:
                          case Str(s) if s.nonEmpty => Some(s)
                          case Num(n) => Some(n.toString)
                          case _ => None
                        idOpt.toList.map: id =>
                          val title = eo.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                          val read = eo.get("read").exists(_.bool)
                          val feedName = eo.get("feedName").collect { case Str(s) => s }
                          val published = formatPublished(eo.get("published").collect { case Num(n) => n.toLong })
                          val rowSelected = selEntry.contains(id)
                          <.div(
                            ^.key := id,
                            ^.padding := "0.35rem 0.4rem",
                            ^.borderBottom := "1px solid #eee",
                            ^.cursor := "pointer",
                            ^.backgroundColor := (if rowSelected then "#f0f7ff" else "transparent"),
                            ^.onClick --> setSelEntry(Some(id)),
                            <.div(if read then <.span(^.color := "#888", title) else <.strong(title)),
                            <.div(^.fontSize := "0.8rem", ^.color := "#666", feedName.getOrElse(""), " ", published)
                          )
                      .toIndexedSeq*
                  )
              )
            ),
            <.div(
              ^.width := "6px",
              ^.cursor := "col-resize",
              ^.backgroundColor := "#efefef",
              ^.flexShrink := "0",
              ^.onMouseDown ==> ((e: japgolly.scalajs.react.ReactMouseEventFrom[dom.html.Element]) =>
                Callback(e.preventDefault()) >> startListingResizeFrom(e.clientX)
              )
            ),
            <.div(
              ^.flex := "1",
              ^.minWidth := "0",
              ^.minHeight := "0",
              ^.paddingLeft := "0.75rem",
              ^.overflowY := "auto",
              entryJv.fold[TagMod](
                <.p(^.color := "#888", "Select an article to read.")
              ): dj =>
                val o = dj.obj
                val title = o.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                val url = o.get("url").collect { case Str(s) => s }
                val content = o.get("content").collect { case Str(s) => s }.getOrElse("")
                val previewTextOnly = truncateText(stripHtmlToText(content), settings.previewMaxChars)
                val previewHtml = truncateText(content, settings.previewMaxChars)
                val selectedRead = o.get("read").exists(_.bool)
                <.div(
                  <.h2(^.fontSize := "1.15rem", ^.marginTop := "0", title),
                  <.p(
                    <.button(^.marginRight := "0.35rem", ^.onClick --> markSelected(true), "Mark read"),
                    <.button(^.onClick --> markSelected(false), "Mark unread"),
                    " ",
                    if selectedRead then <.span(^.color := "#666", "read") else <.span(^.color := "#1a6f2b", "unread")
                  ),
                  url.fold[TagMod](EmptyVdom): u =>
                    <.p(
                      <.a(
                        ^.href := "#",
                        ^.onClick ==> ((e: japgolly.scalajs.react.ReactEvent) =>
                          Callback(e.preventDefault()) >>
                            openArticleUrl(u, o.get("id").collect { case Str(s) => s }.getOrElse(""))
                        ),
                        "Open original in new tab →"
                      )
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
                    s"Preview max ${settings.previewMaxChars} chars. Auto-mark after ${settings.dwellSeconds}s or when opening the link."
                  )
                )
            )
          )
        )
