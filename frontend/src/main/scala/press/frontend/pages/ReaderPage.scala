package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import press.frontend.ApiClient
import press.frontend.CategoryTreeParse
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js.URIUtils
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class ReaderProps(onLogout: Callback)

object ReaderPage:
  given Reusability[ReaderProps] = Reusability.always

  private given Reusability[(Option[Long], String)] =
    Reusability.by((t: (Option[Long], String)) => (t._1.map(_.toString).getOrElse(""), t._2))

  private def creds: Option[(String, String)] = Session.load()

  private def entriesPath(sel: Option[Long], readType: String): String =
    val rt = readType
    sel match
      case None =>
        s"/rest/category/entries?id=all&readType=$rt&offset=0&limit=50&includeContent=false"
      case Some(id) =>
        s"/rest/feed/entries?id=$id&readType=$rt&offset=0&limit=50&includeContent=false"

  private def stripHtmlToText(raw: String): String =
    if raw.isEmpty then ""
    else
      val el = dom.document.createElement("div")
      el.innerHTML = raw
      Option(el.textContent).map(_.trim).getOrElse("")

  private def previewText(rawHtml: String, maxLines: Int, maxChars: Int): String =
    val t = stripHtmlToText(rawHtml)
    val lines = t.linesIterator.take(maxLines).toList
    val joined = lines.mkString("\n")
    if joined.length > maxChars then joined.take(maxChars) + "…"
    else joined

  private def clearDwellTimer(h: Option[Int]): Unit =
    h.foreach(dom.window.clearTimeout)

  val component =
    ScalaFn
      .withHooks[ReaderProps]
      .useState(List.empty[(Long, String)])
      .useState(Option.empty[Long])
      .useState("ALL")
      .useState(Option.empty[Value])
      .useState(Option.empty[String])
      .useState(Option.empty[String])
      .useState(Option.empty[Value])
      .useState(Option.empty[Int])
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                case Success(Right(sv)) =>
                  sv.obj.get("readingMode").collect { case Str(rm) if rm == "UNREAD" || rm == "ALL" => rm }.foreach:
                    rm => ctx.hook3.setState.value(rm).runNow()
                case Success(Left(msg)) if ApiClient.isHttpUnauthorized(msg) =>
                  ctx.props.onLogout.runNow()
                case _ => ()
              ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(CategoryTreeParse.readerPairs(v)).runNow()
                case Success(Left(msg)) =>
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                  else ctx.hook5.setState.value(Some(msg)).runNow()
                case Failure(_) => ()
        }
      }
      .useEffectWithDepsBy(ctx => (ctx.hook2.value, ctx.hook3.value)) { ctx => key =>
        Callback {
          clearDwellTimer(ctx.hook8.value)
          ctx.hook8.setState.value(None).runNow()
          ctx.hook6.setState.value(None).runNow()
          ctx.hook7.setState.value(None).runNow()
          creds match
            case None => ()
            case Some(c) =>
              val path = entriesPath(key._1, key._2)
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
                                        val path = entriesPath(ctx.hook2.value, ctx.hook3.value)
                                        ApiClient.getJson(path, Some(c2)).onComplete:
                                          case Success(Right(jv)) =>
                                            ctx.hook4.setState(Some(jv)).runNow()
                                          case _ => ()
                                        val enc2 = URIUtils.encodeURIComponent(eid)
                                        ApiClient.getJson(s"/rest/entry/get?id=$enc2", Some(c2)).onComplete:
                                          case Success(Right(jv)) =>
                                            ctx.hook7.setState(Some(jv)).runNow()
                                          case _ => ()
                                      case Success(Left(msg)) =>
                                        if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                                      case Failure(_) => ()
                            },
                            10000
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
        val treeRows = ctx.hook1.value
        val selFeed = ctx.hook2.value
        val readType = ctx.hook3.value
        val entriesJv = ctx.hook4.value
        val err = ctx.hook5.value
        val selEntry = ctx.hook6.value
        val entryJv = ctx.hook7.value
        def setSel(f: Option[Long]): Callback = ctx.hook2.setState.value(f)
        def setRead(t: String): Callback = ctx.hook3.setState.value(t)
        def setSelEntry(id: Option[String]): Callback = ctx.hook6.setState.value(id)
        def refreshEntries: Callback =
          Callback {
            creds match
              case None => ()
              case Some(c) =>
                val path = entriesPath(selFeed, readType)
                ApiClient.getJson(path, Some(c)).onComplete:
                  case Success(Right(v)) =>
                    ctx.hook4.setState(Some(v)).runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                    else ctx.hook5.setState(Some(msg)).runNow()
                  case Failure(_) => ()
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
                    dom.window.open(url, "_blank", "noopener,noreferrer")
                  case _ =>
                    dom.window.open(url, "_blank", "noopener,noreferrer")
          }
        <.div(
          ^.display := "flex",
          ^.minHeight := "100vh",
          ^.fontFamily := "system-ui, sans-serif",
          <.aside(
            ^.width := "14rem",
            ^.flexShrink := "0",
            ^.borderRight := "1px solid #ccc",
            ^.padding := "0.5rem",
            <.div(
              ^.display := "flex",
              ^.justifyContent := "space-between",
              ^.alignItems := "center",
              <.strong("Subscriptions"),
              <.button(^.onClick --> props.onLogout, "Logout")
            ),
            <.button(
              ^.width := "100%",
              ^.margin := "0.25rem 0",
              ^.onClick --> setSel(None),
              if selFeed.isEmpty then <.strong("All feeds") else "All feeds"
            ),
            <.div(
              treeRows.map: (id, label) =>
                <.button(
                  ^.key := id.toString,
                  ^.width := "100%",
                  ^.textAlign := "left",
                  ^.margin := "0.1rem 0",
                  ^.onClick --> setSel(Some(id)),
                  label
                )
              .toIndexedSeq*
            ),
            <.p(^.marginTop := "0.5rem", ^.fontSize := "0.9rem", <.a(^.href := "#/subscriptions", "Manage subscriptions…"))
          ),
          <.main(
            ^.flexGrow := "1",
            ^.display := "flex",
            ^.flexDirection := "row",
            ^.minWidth := "0",
            ^.padding := "0.75rem",
            <.div(
              ^.flex := "0 0 42%",
              ^.minWidth := "12rem",
              ^.maxWidth := "28rem",
              ^.borderRight := "1px solid #e0e0e0",
              ^.paddingRight := "0.75rem",
              err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
              <.div(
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
                )
              ),
              entriesJv.fold[TagMod](<.p("Loading…")): jv =>
                val entries: Arr = jv.obj.get("entries") match
                  case Some(a: Arr) => a
                  case _ => Arr()
                <.div(
                  entries.value.toList
                    .flatMap: ev =>
                      val eo = ev.obj
                      val idOpt = eo.get("id") flatMap:
                        case Str(s) if s.nonEmpty => Some(s)
                        case Num(n) => Some(n.toString)
                        case _ => None
                      idOpt.toList.map: id =>
                        val title = eo.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                        val read = eo.get("read").exists(_.bool)
                        val url = eo.get("url").collect { case Str(s) => s }
                        val rowSelected = selEntry.contains(id)
                        <.div(
                          ^.key := id,
                          ^.padding := "0.35rem 0.4rem",
                          ^.borderBottom := "1px solid #eee",
                          ^.cursor := "pointer",
                          ^.backgroundColor := (if rowSelected then "#f0f7ff" else "transparent"),
                          ^.onClick --> setSelEntry(Some(id)),
                          <.div(
                            url.fold[TagMod](<.span(title))(u =>
                              <.a(
                                ^.href := "#",
                                ^.onClick ==> ((e: japgolly.scalajs.react.ReactEvent) =>
                                  Callback(e.preventDefault()) >> openArticleUrl(u, id)
                                ),
                                title
                              )
                            ),
                            " ",
                            if read then <.span(^.color := "#888", "read")
                            else
                              <.button(
                                ^.onClick ==> ((e: japgolly.scalajs.react.ReactEvent) =>
                                  Callback(e.stopPropagation()) >> Callback {
                                    creds match
                                      case None => ()
                                      case Some(c) =>
                                        val mark = Obj("id" -> Str(id), "read" -> true)
                                        ApiClient.postJson("/rest/entry/mark", mark, Some(c)).onComplete:
                                          case Success(Right(_)) => refreshEntries.runNow()
                                          case Success(Left(msg)) =>
                                            if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                                          case Failure(_) => ()
                                  }
                                ),
                                "Mark read"
                              )
                          )
                        )
                    .toIndexedSeq*
                )
            ),
            <.div(
              ^.flex := "1",
              ^.minWidth := "0",
              ^.paddingLeft := "0.75rem",
              ^.overflowY := "auto",
              entryJv.fold[TagMod](
                <.p(^.color := "#888", "Select an article to read.")
              ): dj =>
                val o = dj.obj
                val title = o.get("title").collect { case Str(s) => s }.getOrElse("(no title)")
                val url = o.get("url").collect { case Str(s) => s }
                val content = o.get("content").collect { case Str(s) => s }.getOrElse("")
                val preview = previewText(content, 200, 16000)
                <.div(
                  <.h2(^.fontSize := "1.15rem", ^.marginTop := "0", title),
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
                  <.pre(
                    ^.whiteSpace := "pre-wrap",
                    ^.fontFamily := "system-ui, sans-serif",
                    ^.fontSize := "0.95rem",
                    ^.lineHeight := "1.5",
                    preview
                  ),
                  <.p(^.fontSize := "0.8rem", ^.color := "#666", "Showing plain-text preview (first ~200 lines / 16k chars). Unread: marks read after 10s or when you open the link.")
                )
            )
          )
        )
