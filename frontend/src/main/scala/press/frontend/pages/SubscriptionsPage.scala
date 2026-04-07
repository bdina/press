package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import press.frontend.ApiClient
import press.frontend.CategoryTreeParse
import press.frontend.CategoryTreeParse.FeedRow
import press.frontend.Session
import press.frontend.components.AddFeedForm
import press.frontend.components.AddFeedProps
import press.frontend.components.IndeterminateRefreshProgress
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class SubscriptionsProps(onUnauthorized: Callback)

object SubscriptionsPage:
  given Reusability[SubscriptionsProps] = Reusability.always

  private def creds: Option[(String, String)] = Session.load()

  val component =
    ScalaFn
      .withHooks[SubscriptionsProps]
      .useState(List.empty[FeedRow])
      .useState(List.empty[(String, String)])
      .useState(false)
      .useState(Option.empty[Long])
      .useState("")
      .useState("")
      .useState(Option.empty[String])
      .useState(false)
      .useState("")
      .useState(false)
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook8.setState.value(true).runNow()
              ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(CategoryTreeParse.feedsFromTree(v)).runNow()
                  ctx.hook2.setState.value(CategoryTreeParse.categoryFolderOptions(v)).runNow()
                  ctx.hook8.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook8.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onUnauthorized.runNow()
                  else ctx.hook7.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook8.setState.value(false).runNow()
        }
      }
      .render: ctx =>
        val props = ctx.props
        val feeds = ctx.hook1.value
        val catOpts = ctx.hook2.value
        val formOpen = ctx.hook3.value
        val selId = ctx.hook4.value
        val editName = ctx.hook5.value
        val editCat = ctx.hook6.value
        val err = ctx.hook7.value
        val loading = ctx.hook8.value
        val editFilter = ctx.hook9.value
        val refreshAllInProgress = ctx.hook10.value
        def setErr(m: Option[String]): Callback = ctx.hook7.setState.value(m)
        def refresh: Callback = Callback {
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook8.setState.value(true).runNow()
              ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(CategoryTreeParse.feedsFromTree(v)).runNow()
                  ctx.hook2.setState.value(CategoryTreeParse.categoryFolderOptions(v)).runNow()
                  ctx.hook8.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook8.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                  else ctx.hook7.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook8.setState.value(false).runNow()
        }
        def closeForm: Callback =
          ctx.hook3.setState.value(false) >>
            ctx.hook4.setState.value(None) >>
            ctx.hook5.setState.value("") >>
            ctx.hook6.setState.value("") >>
            ctx.hook9.setState.value("") >>
            setErr(None)
        def selectNew: Callback =
          ctx.hook3.setState.value(true) >>
            ctx.hook4.setState.value(None) >>
            setErr(None)
        def selectFeed(row: FeedRow): Callback =
          ctx.hook3.setState.value(true) >>
            ctx.hook4.setState.value(Some(row.id)) >>
            ctx.hook5.setState.value(row.title) >>
            ctx.hook6.setState.value(row.categoryId.getOrElse("")) >>
            ctx.hook9.setState.value(row.filter.getOrElse("")) >>
            setErr(None)
        def saveEdit: Callback =
          setErr(None) >> Callback {
            selId match
              case None => ()
              case Some(fid) =>
                val nameTrim = editName.trim
                if nameTrim.isEmpty then ctx.hook7.setState.value(Some("Title is required.")).runNow()
                else
                  val filtField: Value =
                    if editFilter.trim.isEmpty then Null else Str(editFilter.trim)
                  val body = Obj(
                    "id" -> Num(fid.toDouble),
                    "name" -> Str(nameTrim),
                    "categoryId" -> Str(editCat.trim),
                    "filter" -> filtField
                  )
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient.postJson("/rest/feed/modify", body, Some(c)).onComplete:
                        case Success(Right(_)) =>
                          closeForm.runNow()
                          refresh.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook7.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def removeSelected: Callback =
          setErr(None) >> Callback {
            selId match
              case None => ctx.hook7.setState.value(Some("Select a subscription to remove.")).runNow()
              case Some(fid) =>
                val title = feeds.find(_.id == fid).map(_.title).getOrElse(s"feed $fid")
                if !dom.window.confirm(s"Unsubscribe from $title?") then ()
                else
                  val body = Obj("id" -> Num(fid.toDouble))
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient.postJson("/rest/feed/unsubscribe", body, Some(c)).onComplete:
                        case Success(Right(_)) =>
                          closeForm.runNow()
                          refresh.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook7.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def exportOpml: Callback =
          setErr(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                ApiClient.downloadGet("/rest/feed/export", Some(c), "subscriptions.opml").onComplete:
                  case Success(Right(_)) => ()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                    else ctx.hook7.setState.value(Some(msg)).runNow()
                  case Failure(ex) => ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def refreshAllFeeds: Callback =
          setErr(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                ctx.hook10.setState.value(true).runNow()
                ApiClient.getIgnoreBody("/rest/feed/refreshAll", Some(c)).onComplete:
                  case Success(Right(_)) =>
                    ctx.hook10.setState.value(false).runNow()
                    refresh.runNow()
                  case Success(Left(msg)) =>
                    ctx.hook10.setState.value(false).runNow()
                    if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                    else ctx.hook7.setState.value(Some(msg)).runNow()
                  case Failure(ex) =>
                    ctx.hook10.setState.value(false).runNow()
                    ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def importOpmlFile(ev: japgolly.scalajs.react.ReactEventFromInput): Callback =
          Callback {
            val files = ev.target.files
            if files == null || files.length == 0 then ()
            else
              val f = files(0)
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postMultipartFile("/rest/feed/import", f, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ev.target.value = ""
                      refresh.runNow()
                    case Success(Left(msg)) =>
                      ev.target.value = ""
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook7.setState.value(Some(msg)).runNow()
                    case Failure(ex) =>
                      ev.target.value = ""
                      ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        <.div(
          ^.padding := "1rem",
          ^.maxWidth := "48rem",
          <.h2("Subscriptions"),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
          if loading then <.p("Loading…")
          else
            TagMod(
              <.div(
                ^.marginBottom := "0.75rem",
                <.button(^.marginRight := "0.5rem", ^.onClick --> selectNew, "New subscription"),
                TagMod.when(formOpen)(<.button(^.onClick --> closeForm, "Close"))
              ),
              <.div(
                ^.marginBottom := "0.75rem",
                <.button(^.marginRight := "0.5rem", ^.onClick --> exportOpml, "Export OPML"),
                <.label(
                  ^.marginRight := "0.5rem",
                  ^.display := "inline-block",
                  <.input(
                    ^.`type` := "file",
                    ^.accept := ".opml,application/xml,text/xml",
                    ^.onChange ==> importOpmlFile
                  ),
                  " Import OPML"
                ),
                <.button(
                  ^.disabled := refreshAllInProgress,
                  ^.onClick --> refreshAllFeeds,
                  "Refresh all feeds"
                ),
                IndeterminateRefreshProgress.when(refreshAllInProgress)
              ),
              <.table(
                ^.width := "100%",
                ^.borderCollapse := "collapse",
                <.thead(
                  <.tr(
                    <.th(^.textAlign := "left", "Id"),
                    <.th(^.textAlign := "left", "Feed"),
                    <.th(^.textAlign := "left", "URL"),
                    <.th(^.textAlign := "right", "Unread")
                  )
                ),
                <.tbody(
                  feeds.map: r =>
                    val selected = selId.contains(r.id)
                    <.tr(
                      ^.key := r.id.toString,
                      ^.cursor := "pointer",
                      ^.background := (if selected then "#e8f4ff" else "transparent"),
                      ^.onClick --> selectFeed(r),
                      <.td(r.id.toString),
                      <.td(r.title),
                      <.td(^.fontSize := "0.85rem", r.feedUrl),
                      <.td(^.textAlign := "right", r.unread.toString)
                    )
                  .toIndexedSeq*
                )
              ),
              TagMod.when(formOpen):
                TagMod(
                  TagMod.when(selId.isEmpty)(
                    TagMod(
                      <.h3(^.marginTop := "1rem", "New subscription"),
                      AddFeedForm.component(
                        AddFeedProps(
                          onDone = closeForm >> refresh,
                          onUnauthorized = props.onUnauthorized
                        )
                      )
                    )
                  ),
                  TagMod.when(selId.isDefined)(
                    TagMod(
                      <.h3(
                        ^.marginTop := "1rem",
                        selId match
                          case Some(id) =>
                            val t = feeds.find(_.id == id).map(_.title).getOrElse("subscription")
                            s"Edit subscription ($id): $t"
                          case None => "Edit subscription"
                      ),
                      <.label(^.htmlFor := "sub-name", "Display name"),
                      <.input(
                        ^.`type` := "text",
                        ^.id := "sub-name",
                        ^.width := "100%",
                        ^.value := editName,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook5.setState.value(e.target.value)
                        )
                      ),
                      <.label(^.htmlFor := "sub-folder", "Folder"),
                      <.select(
                        ^.id := "sub-folder",
                        ^.width := "100%",
                        ^.marginTop := "0.35rem",
                        ^.value := editCat,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook6.setState.value(e.target.value)
                        )
                      )(
                        catOpts.map: (cid, label) =>
                          <.option(^.key := s"cat-$cid", ^.value := cid, label)
                        .toIndexedSeq*
                      ),
                      <.label(^.htmlFor := "sub-filter", "Keyword filter (optional)"),
                      <.input(
                        ^.`type` := "text",
                        ^.id := "sub-filter",
                        ^.width := "100%",
                        ^.placeholder := "Only show posts matching this text in title or body",
                        ^.value := editFilter,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook9.setState.value(e.target.value)
                        )
                      ),
                      <.div(
                        ^.marginTop := "0.75rem",
                        <.button(^.marginRight := "0.5rem", ^.onClick --> saveEdit, "Save"),
                        <.button(^.onClick --> removeSelected, "Remove")
                      )
                    )
                  )
                )
            )
        )
