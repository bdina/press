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
      .useState(Option.empty[Value])
      .useState(false)
      .useState(Option.empty[String])
      .useState("")
      .useState("")
      .useState("")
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
                  ctx.hook11.setState.value(Some(v)).runNow()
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
        val categoryTree = ctx.hook11.value
        val folderFormOpen = ctx.hook12.value
        val folderSelId = ctx.hook13.value
        val folderName = ctx.hook14.value
        val folderParent = ctx.hook15.value
        val editUrl = ctx.hook16.value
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
                  ctx.hook11.setState.value(Some(v)).runNow()
                  ctx.hook8.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook8.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                  else ctx.hook7.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook8.setState.value(false).runNow()
        }
        val folderOptsOnly = catOpts.filter(_._1.nonEmpty)
        def editParentOpts: List[(String, String)] =
          categoryTree match
            case Some(t) =>
              folderSelId match
                case Some(fid) if fid.nonEmpty =>
                  CategoryTreeParse.parentPickerOptions(
                    t,
                    CategoryTreeParse.categorySubtreeIdSet(t, fid)
                  )
                case _ => CategoryTreeParse.categoryFolderOptions(t)
            case None => Nil
        def closeFolderForm: Callback =
          ctx.hook12.setState.value(false) >>
            ctx.hook13.setState.value(None) >>
            ctx.hook14.setState.value("") >>
            ctx.hook15.setState.value("") >>
            setErr(None)
        def selectNewFolder: Callback =
          ctx.hook12.setState.value(true) >>
            ctx.hook13.setState.value(None) >>
            ctx.hook14.setState.value("") >>
            ctx.hook15.setState.value("") >>
            setErr(None)
        def selectFolderRow(folderId: String, label: String): Callback =
          ctx.hook12.setState.value(true) >>
            ctx.hook13.setState.value(Some(folderId)) >>
            ctx.hook14.setState.value(label.split(" / ").lastOption.getOrElse(label)) >>
            ctx.hook15.setState.value(
              categoryTree.fold("")(CategoryTreeParse.categoryParentIdForFolder(_, folderId))
            ) >>
            setErr(None)
        def createFolder: Callback =
          setErr(None) >> Callback {
            val n = folderName.trim
            if n.isEmpty then ctx.hook7.setState.value(Some("Folder name is required.")).runNow()
            else
              val body =
                if folderParent.trim.isEmpty then Obj("name" -> Str(n))
                else Obj("name" -> Str(n), "parentId" -> Str(folderParent.trim))
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJson("/rest/category/add", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      closeFolderForm.runNow()
                      refresh.runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook7.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def saveFolder: Callback =
          setErr(None) >> Callback {
            val idOpt = folderSelId.flatMap(_.trim.toLongOption)
            val nameTrim = folderName.trim
            if idOpt.isEmpty then
              ctx.hook7.setState.value(Some("Select a folder to edit.")).runNow()
            else if nameTrim.isEmpty then
              ctx.hook7.setState.value(Some("Folder name is required.")).runNow()
            else
              val body = Obj(
                "id" -> Num(idOpt.get.toDouble),
                "name" -> Str(nameTrim),
                "parentId" -> Str(folderParent.trim)
              )
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJson("/rest/category/modify", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      closeFolderForm.runNow()
                      refresh.runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook7.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def deleteFolder: Callback =
          setErr(None) >> Callback {
            folderSelId.flatMap(_.trim.toLongOption) match
              case None => ctx.hook7.setState.value(Some("Select a folder to delete.")).runNow()
              case Some(fid) =>
                val fidStr = fid.toString
                val label = folderOptsOnly.find(_._1 == fidStr).map(_._2).getOrElse("this folder")
                val msg =
                  s"""Delete "$label"? Subscriptions in this folder become uncategorized; subfolders move to the top level."""
                if !dom.window.confirm(msg) then ()
                else
                  val body = Obj("id" -> Num(fid.toDouble))
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient.postJson("/rest/category/delete", body, Some(c)).onComplete:
                        case Success(Right(_)) =>
                          closeFolderForm.runNow()
                          refresh.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook7.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook7.setState.value(Some(ex.getMessage)).runNow()
          }
        def closeForm: Callback =
          ctx.hook3.setState.value(false) >>
            ctx.hook4.setState.value(None) >>
            ctx.hook5.setState.value("") >>
            ctx.hook6.setState.value("") >>
            ctx.hook9.setState.value("") >>
            ctx.hook16.setState.value("") >>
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
            ctx.hook16.setState.value(row.feedUrl) >>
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
                    "filter" -> filtField,
                    "url" -> Str(editUrl.trim)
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
          ^.className := "press-page-container",
          <.h2(^.className := "press-page-title", "Subscriptions"),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.className := "press-alert press-alert-error", m)),
          if loading then <.p(^.className := "press-hint", "Loading…")
          else
            TagMod(
              <.section(
                ^.className := "press-card",
                <.h3(^.className := "press-card-title", "Folders"),
                <.p(
                  ^.className := "press-card-subtitle",
                  "Deleting a folder uncategorizes its subscriptions and moves subfolders to the top level."
                ),
                <.div(
                  ^.className := "press-btn-row",
                  ^.marginBottom := "0.75rem",
                  <.button(^.`type` := "button", ^.className := "press-btn", ^.onClick --> selectNewFolder, "New folder"),
                  TagMod.when(folderFormOpen)(
                    <.button(^.`type` := "button", ^.className := "press-btn press-btn-subtle", ^.onClick --> closeFolderForm, "Close")
                  )
                ),
                <.div(
                  ^.className := "press-table-wrap",
                  <.table(
                    ^.className := "press-table",
                    <.thead(
                      <.tr(
                        <.th("Id"),
                        <.th("Folder")
                      )
                    ),
                    <.tbody(
                      folderOptsOnly.map: (fid, lab) =>
                        val selected = folderFormOpen && folderSelId.contains(fid)
                        <.tr(
                          ^.key := s"fld-$fid",
                          ^.className := (if selected then "is-selected" else ""),
                          ^.onClick --> selectFolderRow(fid, lab),
                          <.td(fid),
                          <.td(lab)
                        )
                      .toIndexedSeq*
                    )
                  )
                ),
                TagMod.when(folderFormOpen):
                  TagMod(
                    TagMod.when(folderSelId.isEmpty)(
                      <.div(
                        ^.marginTop := "1rem",
                        <.h3(^.className := "press-card-title", "New folder"),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "fld-new-name", "Name"),
                          <.input(
                            ^.`type` := "text",
                            ^.id := "fld-new-name",
                            ^.className := "press-input",
                            ^.value := folderName,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook14.setState.value(e.target.value)
                            )
                          )
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "fld-new-parent", "Parent"),
                          <.select(
                            ^.id := "fld-new-parent",
                            ^.className := "press-select",
                            ^.value := folderParent,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook15.setState.value(e.target.value)
                            )
                          )(
                            catOpts.map: (cid, lab) =>
                              <.option(^.key := s"np-$cid", ^.value := cid, lab)
                            .toIndexedSeq*
                          )
                        ),
                        <.div(
                          ^.className := "press-btn-row",
                          <.button(
                            ^.`type` := "button",
                            ^.className := "press-btn press-btn-primary",
                            ^.onClick --> createFolder,
                            "Create folder"
                          )
                        )
                      )
                    ),
                    TagMod.when(folderSelId.isDefined)(
                      <.div(
                        ^.marginTop := "1rem",
                        <.h3(
                          ^.className := "press-card-title",
                          folderSelId match
                            case Some(id) =>
                              val t = folderOptsOnly.find(_._1 == id).map(_._2).getOrElse("folder")
                              s"Edit folder ($id): $t"
                            case None => "Edit folder"
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "fld-edit-name", "Name"),
                          <.input(
                            ^.`type` := "text",
                            ^.id := "fld-edit-name",
                            ^.className := "press-input",
                            ^.value := folderName,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook14.setState.value(e.target.value)
                            )
                          )
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "fld-edit-parent", "Parent"),
                          <.select(
                            ^.id := "fld-edit-parent",
                            ^.className := "press-select",
                            ^.value := folderParent,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook15.setState.value(e.target.value)
                            )
                          )(
                            editParentOpts.map: (cid, lab) =>
                              <.option(^.key := s"ep-$cid", ^.value := cid, lab)
                            .toIndexedSeq*
                          )
                        ),
                        <.div(
                          ^.className := "press-btn-row",
                          <.button(^.`type` := "button", ^.className := "press-btn press-btn-primary", ^.onClick --> saveFolder, "Save"),
                          <.button(^.`type` := "button", ^.className := "press-btn press-btn-danger", ^.onClick --> deleteFolder, "Delete")
                        )
                      )
                    )
                  )
              ),
              <.section(
                ^.className := "press-card",
                <.h3(^.className := "press-card-title", "Feeds"),
                <.div(
                  ^.className := "press-btn-row",
                  ^.marginBottom := "0.75rem",
                  <.button(^.`type` := "button", ^.className := "press-btn press-btn-primary", ^.onClick --> selectNew, "New subscription"),
                  TagMod.when(formOpen)(
                    <.button(^.`type` := "button", ^.className := "press-btn press-btn-subtle", ^.onClick --> closeForm, "Close")
                  ),
                  <.button(^.`type` := "button", ^.className := "press-btn", ^.onClick --> exportOpml, "Export OPML"),
                  <.label(
                    ^.className := "press-checkbox-label",
                    <.input(
                      ^.`type` := "file",
                      ^.className := "press-file-input",
                      ^.accept := ".opml,application/xml,text/xml",
                      ^.onChange ==> importOpmlFile
                    ),
                    "Import OPML"
                  ),
                  <.button(
                    ^.`type` := "button",
                    ^.className := "press-btn",
                    ^.disabled := refreshAllInProgress,
                    ^.onClick --> refreshAllFeeds,
                    "Refresh all feeds"
                  )
                ),
                IndeterminateRefreshProgress.when(refreshAllInProgress),
                <.div(
                  ^.className := "press-table-wrap",
                  ^.marginTop := "0.5rem",
                  <.table(
                    ^.className := "press-table",
                    <.thead(
                      <.tr(
                        <.th("Id"),
                        <.th("Feed"),
                        <.th("URL"),
                        <.th(^.className := "press-table-num", "Unread")
                      )
                    ),
                    <.tbody(
                      feeds.map: r =>
                        val selected = selId.contains(r.id)
                        <.tr(
                          ^.key := r.id.toString,
                          ^.className := (if selected then "is-selected" else ""),
                          ^.onClick --> selectFeed(r),
                          <.td(r.id.toString),
                          <.td(r.title),
                          <.td(^.className := "press-table-url", r.feedUrl),
                          <.td(^.className := "press-table-num", r.unread.toString)
                        )
                      .toIndexedSeq*
                    )
                  )
                ),
                TagMod.when(formOpen):
                  TagMod(
                    TagMod.when(selId.isEmpty)(
                      <.div(
                        ^.marginTop := "1rem",
                        <.h3(^.className := "press-card-title", "New subscription"),
                        AddFeedForm.component(
                          AddFeedProps(
                            onDone = closeForm >> refresh,
                            onUnauthorized = props.onUnauthorized
                          )
                        )
                      )
                    ),
                    TagMod.when(selId.isDefined)(
                      <.div(
                        ^.marginTop := "1rem",
                        <.h3(
                          ^.className := "press-card-title",
                          selId match
                            case Some(id) =>
                              val t = feeds.find(_.id == id).map(_.title).getOrElse("subscription")
                              s"Edit subscription ($id): $t"
                            case None => "Edit subscription"
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "sub-name", "Display name"),
                          <.input(
                            ^.`type` := "text",
                            ^.id := "sub-name",
                            ^.className := "press-input",
                            ^.value := editName,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook5.setState.value(e.target.value)
                            )
                          )
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "sub-folder", "Folder"),
                          <.select(
                            ^.id := "sub-folder",
                            ^.className := "press-select",
                            ^.value := editCat,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook6.setState.value(e.target.value)
                            )
                          )(
                            catOpts.map: (cid, label) =>
                              <.option(^.key := s"cat-$cid", ^.value := cid, label)
                            .toIndexedSeq*
                          )
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "sub-url", "Feed URL"),
                          <.input(
                            ^.`type` := "text",
                            ^.id := "sub-url",
                            ^.className := "press-input",
                            ^.value := editUrl,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook16.setState.value(e.target.value)
                            )
                          )
                        ),
                        <.div(
                          ^.className := "press-field",
                          <.label(^.className := "press-field-label", ^.htmlFor := "sub-filter", "Keyword filter (optional)"),
                          <.input(
                            ^.`type` := "text",
                            ^.id := "sub-filter",
                            ^.className := "press-input",
                            ^.placeholder := "Only show posts matching this text in title or body",
                            ^.value := editFilter,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook9.setState.value(e.target.value)
                            )
                          )
                        ),
                        <.div(
                          ^.className := "press-btn-row",
                          <.button(^.`type` := "button", ^.className := "press-btn press-btn-primary", ^.onClick --> saveEdit, "Save"),
                          <.button(^.`type` := "button", ^.className := "press-btn press-btn-danger", ^.onClick --> removeSelected, "Remove")
                        )
                      )
                    )
                  )
              )
            )
        )
