package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import press.frontend.ApiClient
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.scalajs.js.URIUtils
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class AdminUsersProps(onUnauthorized: Callback)

private final case class AdminListRow(id: String, fullName: Option[String], name: String, email: Option[String])

object AdminUsersPage:
  given Reusability[AdminUsersProps] = Reusability.always

  private def creds: Option[(String, String)] = Session.load()

  private def reloadProfileAdmin(): Unit =
    creds match
      case None => ()
      case Some(c) =>
        ApiClient.getJson("/rest/user/profile", Some(c)).foreach:
          case Right(v) => ApiClient.applyProfileResponse(v)
          case _ => ()

  private def parseUserRows(v: Value): List[AdminListRow] =
    v match
      case a: Arr =>
        a.value.toList.flatMap: e =>
          val o = e.obj
          o.obj.get("id").collect { case Str(s) if s.nonEmpty => s }.map: id =>
            val nm = o.obj.get("name").collect { case Str(s) => s }.getOrElse("?")
            val fn = o.obj.get("fullName").collect { case Str(s) if s.nonEmpty => s }
            val em = o.obj.get("email").collect { case Str(s) if s.nonEmpty => s }
            AdminListRow(id, fn, nm, em)
      case _ => Nil

  val component =
    ScalaFn
      .withHooks[AdminUsersProps]
      .useState(List.empty[AdminListRow])
      .useState(Option.empty[String])
      .useState(false)
      .useState("")
      .useState("")
      .useState("")
      .useState("")
      .useState(true)
      .useState(false)
      .useState(false)
      .useState(Option.empty[String])
      .useState(false)
      .useEffectOnMountBy { ctx =>
        Callback {
          reloadProfileAdmin()
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook12.setState.value(true).runNow()
              ApiClient.getJson("/rest/admin/user/getAll", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(parseUserRows(v)).runNow()
                  ctx.hook12.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook12.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onUnauthorized.runNow()
                  else ctx.hook11.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook12.setState.value(false).runNow()
        }
      }
      .render: ctx =>
        val props = ctx.props
        val rows = ctx.hook1.value
        val selId = ctx.hook2.value
        val formOpen = ctx.hook3.value
        val fullNameV = ctx.hook4.value
        val nameV = ctx.hook5.value
        val emailV = ctx.hook6.value
        val passwordV = ctx.hook7.value
        val enabledV = ctx.hook8.value
        val roleAdminV = ctx.hook9.value
        val expirePwdV = ctx.hook10.value
        val err = ctx.hook11.value
        val loading = ctx.hook12.value
        def setErr(m: Option[String]): Callback = ctx.hook11.setState.value(m)
        def refreshList: Callback = Callback {
          creds match
            case None => ()
            case Some(c) =>
              ApiClient.getJson("/rest/admin/user/getAll", Some(c)).onComplete:
                case Success(Right(v)) => ctx.hook1.setState.value(parseUserRows(v)).runNow()
                case Success(Left(msg)) =>
                  if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                  else ctx.hook11.setState.value(Some(msg)).runNow()
                case Failure(_) => ()
        }
        def closeForm: Callback =
          ctx.hook3.setState.value(false) >>
            ctx.hook2.setState.value(None) >> setErr(None)
        def selectNew: Callback =
          ctx.hook3.setState.value(true) >>
            ctx.hook2.setState.value(None) >>
            ctx.hook4.setState.value("") >>
            ctx.hook5.setState.value("") >>
            ctx.hook6.setState.value("") >>
            ctx.hook7.setState.value("") >>
            ctx.hook8.setState.value(true) >>
            ctx.hook9.setState.value(false) >>
            ctx.hook10.setState.value(false) >>
            setErr(None)
        def selectUser(id: String): Callback =
          ctx.hook3.setState.value(true) >> ctx.hook2.setState.value(Some(id)) >> setErr(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                ApiClient.getJson(s"/rest/admin/user/get/${URIUtils.encodeURIComponent(id)}", Some(c)).onComplete:
                  case Success(Right(o: Obj)) =>
                    ctx.hook4.setState.value(
                      o.obj.get("fullName").collect { case Str(s) => s }.getOrElse("")
                    ).runNow()
                    ctx.hook5.setState.value(o.obj.get("name").collect { case Str(s) => s }.getOrElse("")).runNow()
                    ctx.hook6.setState.value(o.obj.get("email").collect { case Str(s) => s }.getOrElse("")).runNow()
                    val en = o.obj.get("enabled").map(_.bool).getOrElse(true)
                    ctx.hook8.setState.value(en).runNow()
                    ctx.hook9.setState.value(o.obj.get("admin").exists(_.bool)).runNow()
                    ctx.hook10.setState.value(false).runNow()
                    ctx.hook7.setState.value("").runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                    else ctx.hook11.setState.value(Some(msg)).runNow()
                  case Success(Right(_)) | Failure(_) => ()
          }
        def save: Callback =
          setErr(None) >> Callback {
            if nameV.trim.isEmpty then ctx.hook11.setState.value(Some("Username is required.")).runNow()
            else if selId.isEmpty && passwordV.trim.isEmpty then
              ctx.hook11.setState.value(Some("Password is required for new users.")).runNow()
            else
              val parts = scala.collection.mutable.ArrayBuffer[(String, Value)]()
              val fnTrim = fullNameV.trim
              parts += "fullName" -> (if fnTrim.nonEmpty then Str(fnTrim) else Null)
              parts += "name" -> Str(nameV.trim)
              parts += "email" -> (if emailV.trim.nonEmpty then Str(emailV.trim) else Null)
              parts += "enabled" -> Bool(enabledV)
              parts += "admin" -> Bool(roleAdminV)
              selId.foreach(id => parts += "id" -> Str(id))
              if passwordV.trim.nonEmpty then parts += "password" -> Str(passwordV.trim)
              selId.foreach(_ => if expirePwdV then parts += "expirePassword" -> Bool(true))
              val body = Obj.from(parts.toSeq)
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJsonParsed("/rest/admin/user/save", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ctx.hook7.setState.value("").runNow()
                      ctx.hook10.setState.value(false).runNow()
                      refreshList.runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook11.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook11.setState.value(Some(ex.getMessage)).runNow()
            }
        def deleteSelected: Callback =
          setErr(None) >> Callback {
            selId match
              case None => ctx.hook11.setState.value(Some("Select a user to delete.")).runNow()
              case Some(uid) =>
                val label =
                  rows
                    .find(_.id == uid)
                    .map(_.name)
                    .filter(_.nonEmpty)
                    .orElse(Option(nameV.trim).filter(_.nonEmpty))
                val prompt = label.map(n => s"""Delete user "$n"?""").getOrElse("Delete this user?")
                if !dom.window.confirm(prompt) then ()
                else
                  val body = Obj("id" -> Str(uid))
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient.postJson("/rest/admin/user/delete", body, Some(c)).onComplete:
                        case Success(Right(_)) =>
                          closeForm.runNow()
                          refreshList.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook11.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook11.setState.value(Some(ex.getMessage)).runNow()
            }
        if !Session.loadAdmin() then
          <.div(
            ^.className := "press-page-container press-page-container-narrow",
            <.section(
              ^.className := "press-card",
              <.h2(^.className := "press-card-title", "Restricted area"),
              <.p("You do not have access to user management."),
              <.p(^.className := "press-hint", "Sign in as an administrator to use this page.")
            )
          )
        else
          <.div(
            ^.className := "press-page-container",
            <.h2(^.className := "press-page-title", "Users"),
            err.fold[TagMod](EmptyVdom)(m => <.p(^.className := "press-alert press-alert-error", m)),
            if loading then <.p(^.className := "press-hint", "Loading…")
            else
              <.section(
                ^.className := "press-card",
                <.div(
                  ^.className := "press-btn-row",
                  ^.marginBottom := "0.75rem",
                  <.button(^.`type` := "button", ^.className := "press-btn press-btn-primary", ^.onClick --> selectNew, "New user"),
                  TagMod.when(formOpen)(
                    <.button(^.`type` := "button", ^.className := "press-btn press-btn-subtle", ^.onClick --> closeForm, "Close")
                  )
                ),
                <.div(
                  ^.className := "press-table-wrap",
                  <.table(
                    ^.className := "press-table",
                    <.thead(
                      <.tr(
                        <.th("Full name"),
                        <.th("Username"),
                        <.th("Email")
                      )
                    ),
                    <.tbody(
                      rows.map: r =>
                        val selected = selId.contains(r.id)
                        <.tr(
                          ^.key := r.id,
                          ^.className := (if selected then "is-selected" else ""),
                          ^.onClick --> selectUser(r.id),
                          <.td(r.fullName.getOrElse("")),
                          <.td(r.name),
                          <.td(r.email.getOrElse(""))
                        )
                      .toIndexedSeq*
                    )
                  )
                ),
                TagMod.when(formOpen):
                  <.div(
                    ^.marginTop := "1rem",
                    <.h3(
                      ^.className := "press-card-title",
                      selId match
                        case None => "New user"
                        case Some(id) =>
                          rows
                            .find(_.id == id)
                            .map(_.name)
                            .filter(_.nonEmpty)
                            .map(n => s"Edit user: $n")
                            .getOrElse("Edit user")
                    ),
                    <.div(
                      ^.className := "press-field",
                      <.label(^.className := "press-field-label", ^.htmlFor := "adm-fn", "Full name"),
                      <.input(
                        ^.`type` := "text",
                        ^.id := "adm-fn",
                        ^.className := "press-input",
                        ^.value := fullNameV,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook4.setState.value(e.target.value)
                        )
                      )
                    ),
                    <.div(
                      ^.className := "press-field",
                      <.label(^.className := "press-field-label", ^.htmlFor := "adm-n", "Username"),
                      <.input(
                        ^.`type` := "text",
                        ^.id := "adm-n",
                        ^.className := "press-input",
                        ^.value := nameV,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook5.setState.value(e.target.value)
                        )
                      )
                    ),
                    <.div(
                      ^.className := "press-field",
                      <.label(^.className := "press-field-label", ^.htmlFor := "adm-e", "Email"),
                      <.input(
                        ^.`type` := "text",
                        ^.id := "adm-e",
                        ^.className := "press-input",
                        ^.value := emailV,
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook6.setState.value(e.target.value)
                        )
                      )
                    ),
                    <.div(
                      ^.className := "press-field",
                      <.label(^.className := "press-field-label", ^.htmlFor := "adm-p", "Password"),
                      <.input(
                        ^.`type` := "password",
                        ^.id := "adm-p",
                        ^.className := "press-input",
                        ^.placeholder := "Required for new users; leave blank to keep when editing",
                        ^.value := passwordV,
                        ^.autoComplete := "new-password",
                        ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                          ctx.hook7.setState.value(e.target.value)
                        )
                      )
                    ),
                    TagMod.when(selId.isDefined)(
                      <.div(
                        ^.className := "press-field",
                        <.label(
                          ^.className := "press-checkbox-label",
                          <.input(
                            ^.`type` := "checkbox",
                            ^.checked := expirePwdV,
                            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                              ctx.hook10.setState.value(e.target.checked)
                            )
                          ),
                          "Require password change on next sign-in (user signs in with the current password, then sets a new one)"
                        )
                      )
                    ),
                    <.div(
                      ^.className := "press-field",
                      <.label(
                        ^.className := "press-checkbox-label",
                        <.input(
                          ^.`type` := "checkbox",
                          ^.checked := enabledV,
                          ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                            ctx.hook8.setState.value(e.target.checked)
                          )
                        ),
                        "Enabled"
                      )
                    ),
                    <.div(
                      ^.className := "press-field",
                      <.label(
                        ^.className := "press-checkbox-label",
                        <.input(
                          ^.`type` := "checkbox",
                          ^.checked := roleAdminV,
                          ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                            ctx.hook9.setState.value(e.target.checked)
                          )
                        ),
                        "Admin"
                      )
                    ),
                    <.div(
                      ^.className := "press-btn-row",
                      <.button(^.`type` := "button", ^.className := "press-btn press-btn-primary", ^.onClick --> save, "Save"),
                      TagMod.when(selId.isDefined)(
                        <.button(^.`type` := "button", ^.className := "press-btn press-btn-danger", ^.onClick --> deleteSelected, "Delete user")
                      )
                    )
                  )
              )
          )
