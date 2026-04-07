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
      .useState(Option.empty[FeedRow])
      .useState("")
      .useState("")
      .useState(Option.empty[String])
      .useState(false)
      .useState("")
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook7.setState.value(true).runNow()
              ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(CategoryTreeParse.feedsFromTree(v)).runNow()
                  ctx.hook2.setState.value(CategoryTreeParse.categoryFolderOptions(v)).runNow()
                  ctx.hook7.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook7.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onUnauthorized.runNow()
                  else ctx.hook6.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook7.setState.value(false).runNow()
        }
      }
      .render: ctx =>
        val props = ctx.props
        val feeds = ctx.hook1.value
        val catOpts = ctx.hook2.value
        val editing = ctx.hook3.value
        val editName = ctx.hook4.value
        val editCat = ctx.hook5.value
        val err = ctx.hook6.value
        val loading = ctx.hook7.value
        val editFilter = ctx.hook8.value
        def setErr(m: Option[String]): Callback = ctx.hook6.setState.value(m)
        def refresh: Callback = Callback {
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook7.setState.value(true).runNow()
              ApiClient.getJson("/rest/category/get", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(CategoryTreeParse.feedsFromTree(v)).runNow()
                  ctx.hook2.setState.value(CategoryTreeParse.categoryFolderOptions(v)).runNow()
                  ctx.hook7.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook7.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                  else ctx.hook6.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook7.setState.value(false).runNow()
        }
        def startEdit(row: FeedRow): Callback =
          ctx.hook3.setState.value(Some(row)) >>
            ctx.hook4.setState.value(row.title) >>
            ctx.hook5.setState.value(row.categoryId.getOrElse("")) >>
            ctx.hook8.setState.value(row.filter.getOrElse("")) >>
            setErr(None)
        def cancelEdit: Callback =
          ctx.hook3.setState.value(None) >>
            ctx.hook4.setState.value("") >>
            ctx.hook5.setState.value("") >>
            ctx.hook8.setState.value("") >>
            setErr(None)
        def saveEdit: Callback =
          setErr(None) >> Callback {
            editing match
              case None => ()
              case Some(row) =>
                val nameTrim = editName.trim
                if nameTrim.isEmpty then ctx.hook6.setState.value(Some("Title is required.")).runNow()
                else
                  val filtField: Value =
                    if editFilter.trim.isEmpty then Null else Str(editFilter.trim)
                  val body = Obj(
                    "id" -> Num(row.id.toDouble),
                    "name" -> Str(nameTrim),
                    "categoryId" -> Str(editCat.trim),
                    "filter" -> filtField
                  )
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient.postJson("/rest/feed/modify", body, Some(c)).onComplete:
                        case Success(Right(_)) =>
                          cancelEdit.runNow()
                          refresh.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook6.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook6.setState.value(Some(ex.getMessage)).runNow()
          }
        def remove(row: FeedRow): Callback =
          setErr(None) >> Callback {
            if !dom.window.confirm(s"Unsubscribe from ${row.title}?") then ()
            else
              val body = Obj("id" -> Num(row.id.toDouble))
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJson("/rest/feed/unsubscribe", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      if editing.exists(_.id == row.id) then cancelEdit.runNow()
                      refresh.runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook6.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook6.setState.value(Some(ex.getMessage)).runNow()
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
                    else ctx.hook6.setState.value(Some(msg)).runNow()
                  case Failure(ex) => ctx.hook6.setState.value(Some(ex.getMessage)).runNow()
          }
        def refreshAllFeeds: Callback =
          setErr(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                ApiClient.getIgnoreBody("/rest/feed/refreshAll", Some(c)).onComplete:
                  case Success(Right(_)) => refresh.runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                    else ctx.hook6.setState.value(Some(msg)).runNow()
                  case Failure(ex) => ctx.hook6.setState.value(Some(ex.getMessage)).runNow()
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
                      else ctx.hook6.setState.value(Some(msg)).runNow()
                    case Failure(ex) =>
                      ev.target.value = ""
                      ctx.hook6.setState.value(Some(ex.getMessage)).runNow()
          }
        <.div(
          ^.padding := "1rem",
          ^.maxWidth := "52rem",
          ^.fontFamily := "system-ui, sans-serif",
          <.h2("Subscriptions"),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
          if loading then <.p("Loading…")
          else
            TagMod(
              <.div(
                ^.marginBottom := "1rem",
                <.span(^.marginRight := "0.5rem", <.strong("Add feed:")),
                AddFeedForm.component(
                  AddFeedProps(onDone = refresh, onUnauthorized = props.onUnauthorized)
                )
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
                <.button(^.onClick --> refreshAllFeeds, "Refresh all feeds")
              ),
              editing.fold[TagMod](EmptyVdom): row =>
                <.div(
                  ^.marginBottom := "1rem",
                  ^.padding := "0.75rem",
                  ^.border := "1px solid #ccc",
                  <.h3(s"Edit “${row.title}”"),
                  <.label("Display name"),
                  <.input(
                    ^.`type` := "text",
                    ^.width := "100%",
                    ^.value := editName,
                    ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                      ctx.hook4.setState.value(e.target.value)
                    )
                  ),
                  <.label("Folder"),
                  <.select(
                    ^.width := "100%",
                    ^.marginTop := "0.35rem",
                    ^.value := editCat,
                    ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                      ctx.hook5.setState.value(e.target.value)
                    )
                  )(
                    catOpts.map: (cid, label) =>
                      <.option(^.key := s"cat-$cid", ^.value := cid, label)
                    .toIndexedSeq*
                  ),
                  <.label(^.display := "block", ^.marginTop := "0.35rem", "Keyword filter (optional)"),
                  <.input(
                    ^.`type` := "text",
                    ^.width := "100%",
                    ^.placeholder := "Only show posts matching this text in title or body",
                    ^.value := editFilter,
                    ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                      ctx.hook8.setState.value(e.target.value)
                    )
                  ),
                  <.div(
                    ^.marginTop := "0.5rem",
                    <.button(^.marginRight := "0.5rem", ^.onClick --> saveEdit, "Save"),
                    <.button(^.onClick --> cancelEdit, "Cancel")
                  )
                ),
              <.table(
                ^.width := "100%",
                ^.borderCollapse := "collapse",
                <.thead(
                  <.tr(
                    <.th(^.textAlign := "left", "Feed"),
                    <.th(^.textAlign := "left", "URL"),
                    <.th(^.textAlign := "right", "Unread"),
                    <.th(^.textAlign := "right", "")
                  )
                ),
                <.tbody(
                  feeds.map: row =>
                    <.tr(
                      ^.key := row.id.toString,
                      <.td(row.title),
                      <.td(^.fontSize := "0.85rem", row.feedUrl),
                      <.td(^.textAlign := "right", row.unread.toString),
                      <.td(
                        ^.textAlign := "right",
                        <.button(
                          ^.marginRight := "0.35rem",
                          ^.onClick --> startEdit(row),
                          "Edit"
                        ),
                        <.button(^.onClick --> remove(row), "Remove")
                      )
                    )
                  .toIndexedSeq*
                )
              )
            )
        )
