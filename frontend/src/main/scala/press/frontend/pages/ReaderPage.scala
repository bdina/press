package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import press.frontend.ApiClient
import press.frontend.Session
import press.frontend.components.AddFeedForm
import press.frontend.components.AddFeedProps
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class ReaderProps(onLogout: Callback)

object ReaderPage:
  given Reusability[ReaderProps] = Reusability.always

  private given Reusability[(Option[Long], String)] =
    Reusability.by((t: (Option[Long], String)) => (t._1.map(_.toString).getOrElse(""), t._2))

  private def creds: Option[(String, String)] = Session.load()

  private def longId(v: Value): Option[Long] =
    v match
      case n: Num if n.num == n.num.toLong => Some(n.num.toLong)
      case _ => None

  private def extractFeeds(v: Value): List[(Long, String)] =
    def asArr(key: String, o: Obj): Arr =
      o.obj.get(key) match
        case Some(a: Arr) => a
        case _ => Arr()
    def walk(nodes: Arr): List[(Long, String)] =
      nodes.value.toList.flatMap: n =>
        val o = n.obj
        val feedArr = asArr("feeds", o)
        val here =
          feedArr.value.toList.flatMap: f =>
            val fo = f.obj
            fo.obj.get("id").flatMap(longId).map: id =>
              val nm = fo.obj.get("name").map(_.str).filter(_.nonEmpty).getOrElse("Feed")
              (id, nm)
        val kids = asArr("children", o)
        here ++ walk(kids)
    v match
      case a: Arr => walk(a)
      case o: Obj => walk(asArr("children", o))
      case _ => Nil

  private def entriesPath(sel: Option[Long], readType: String): String =
    sel match
      case None =>
        s"/rest/category/entries?id=all&readType=$readType&offset=0&limit=50"
      case Some(id) =>
        s"/rest/feed/entries?id=$id&readType=$readType&offset=0&limit=50"

  val component =
    ScalaFn
      .withHooks[ReaderProps]
      .useState(List.empty[(Long, String)])
      .useState(Option.empty[Long])
      .useState("ALL")
      .useState(Option.empty[Value])
      .useState(Option.empty[String])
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
                  ctx.hook1.setState.value(extractFeeds(v)).runNow()
                case Success(Left(msg)) =>
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onLogout.runNow()
                  else ctx.hook5.setState.value(Some(msg)).runNow()
                case Failure(_) => ()
        }
      }
      .useEffectWithDepsBy(ctx => (ctx.hook2.value, ctx.hook3.value)) { ctx => key =>
        Callback {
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
      .render: ctx =>
        val props = ctx.props
        val treeRows = ctx.hook1.value
        val selFeed = ctx.hook2.value
        val readType = ctx.hook3.value
        val entriesJv = ctx.hook4.value
        val err = ctx.hook5.value
        def setSel(f: Option[Long]): Callback = ctx.hook2.setState.value(f)
        def setRead(t: String): Callback = ctx.hook3.setState.value(t)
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
        <.div(
          ^.display := "flex",
          ^.minHeight := "100vh",
          ^.fontFamily := "system-ui, sans-serif",
          <.aside(
            ^.width := "14rem",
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
            <.hr(),
            <.label("Add feed"),
            AddFeedForm.component(
              AddFeedProps(onDone = refreshEntries, onUnauthorized = props.onLogout)
            )
          ),
          <.main(
            ^.flexGrow := "1",
            ^.padding := "0.75rem",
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
                ^.onClick --> setRead("UNREAD"),
                if readType == "UNREAD" then <.strong("Unread") else "Unread"
              )
            ),
            entriesJv.fold[TagMod](<.p("Loading…")): jv =>
              val entries: Arr = jv.obj.get("entries") match
                case Some(a: Arr) => a
                case _ => Arr()
              <.div(
                entries.value.toList
                  .map: ev =>
                    val eo = ev.obj
                    val id = eo("id").str
                    val title = eo.obj.get("title").map(_.str).getOrElse("(no title)")
                    val read = eo.obj.get("read").exists(_.bool)
                    val url = eo.obj.get("url").map(_.str)
                    <.div(
                      ^.key := id,
                      ^.padding := "0.35rem 0",
                      ^.borderBottom := "1px solid #eee",
                      <.div(
                        url.fold[TagMod](<.span(title))(u => <.a(^.href := u, ^.target := "_blank", title)),
                        " ",
                        if read then <.span(^.color := "#888", "read")
                        else
                          <.button(
                            ^.onClick --> Callback {
                              creds match
                                case None => ()
                                case Some(c) =>
                                  val mark = Obj("id" -> id, "read" -> true)
                                  ApiClient.postJson("/rest/entry/mark", mark, Some(c)).onComplete:
                                    case Success(Right(_)) => refreshEntries.runNow()
                                    case Success(Left(msg)) =>
                                      if ApiClient.isHttpUnauthorized(msg) then props.onLogout.runNow()
                                    case Failure(_) => ()
                            },
                            "Mark read"
                          )
                      )
                    )
                  .toIndexedSeq*
              )
          )
        )
