package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import press.frontend.ApiClient
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class AdminUsersProps(onUnauthorized: Callback)

object AdminUsersPage:
  given Reusability[AdminUsersProps] = Reusability.always

  private def creds: Option[(String, String)] = Session.load()

  private def reloadProfileAdmin(): Unit =
    creds match
      case None => ()
      case Some(c) =>
        ApiClient.getJson("/rest/user/profile", Some(c)).foreach:
          case Right(v) => ApiClient.storeProfileAdmin(v)
          case _ => ()

  private def parseUserRows(v: Value): List[(Long, String)] =
    v match
      case a: Arr =>
        a.value.toList.flatMap: e =>
          val o = e.obj
          val idOpt = o.obj.get("id").collect:
            case n: Num if n.num == n.num.toLong => n.num.toLong
          idOpt.map: id =>
            val nm = o.obj.get("name").collect { case Str(s) => s }.getOrElse("?")
            (id, nm)
      case _ => Nil

  val component =
    ScalaFn
      .withHooks[AdminUsersProps]
      .useState(List.empty[(Long, String)])
      .useState(Option.empty[Long])
      .useState("")
      .useState("")
      .useState("")
      .useState(true)
      .useState(false)
      .useState(Option.empty[String])
      .useState(false)
      .useEffectOnMountBy { ctx =>
        Callback {
          reloadProfileAdmin()
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook9.setState.value(true).runNow()
              ApiClient.getJson("/rest/admin/user/getAll", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState.value(parseUserRows(v)).runNow()
                  ctx.hook9.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook9.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onUnauthorized.runNow()
                  else ctx.hook8.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook9.setState.value(false).runNow()
        }
      }
      .render: ctx =>
        val props = ctx.props
        val rows = ctx.hook1.value
        val selId = ctx.hook2.value
        val nameV = ctx.hook3.value
        val emailV = ctx.hook4.value
        val passwordV = ctx.hook5.value
        val enabledV = ctx.hook6.value
        val roleAdminV = ctx.hook7.value
        val err = ctx.hook8.value
        val loading = ctx.hook9.value
        def setErr(m: Option[String]): Callback = ctx.hook8.setState.value(m)
        def refreshList: Callback = Callback {
          creds match
            case None => ()
            case Some(c) =>
              ApiClient.getJson("/rest/admin/user/getAll", Some(c)).onComplete:
                case Success(Right(v)) => ctx.hook1.setState.value(parseUserRows(v)).runNow()
                case Success(Left(msg)) =>
                  if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                  else ctx.hook8.setState.value(Some(msg)).runNow()
                case Failure(_) => ()
        }
        def selectNew: Callback =
          ctx.hook2.setState.value(None) >>
            ctx.hook3.setState.value("") >>
            ctx.hook4.setState.value("") >>
            ctx.hook5.setState.value("") >>
            ctx.hook6.setState.value(true) >>
            ctx.hook7.setState.value(false) >>
            setErr(None)
        def selectUser(id: Long): Callback =
          ctx.hook2.setState.value(Some(id)) >> setErr(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                ApiClient.getJson(s"/rest/admin/user/get/$id", Some(c)).onComplete:
                  case Success(Right(o: Obj)) =>
                    ctx.hook3.setState.value(o.obj.get("name").collect { case Str(s) => s }.getOrElse("")).runNow()
                    ctx.hook4.setState.value(o.obj.get("email").collect { case Str(s) => s }.getOrElse("")).runNow()
                    val en = o.obj.get("enabled").map(_.bool).getOrElse(true)
                    ctx.hook6.setState.value(en).runNow()
                    ctx.hook7.setState.value(o.obj.get("admin").exists(_.bool)).runNow()
                    ctx.hook5.setState.value("").runNow()
                  case Success(Left(msg)) =>
                    if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                    else ctx.hook8.setState.value(Some(msg)).runNow()
                  case Success(Right(_)) | Failure(_) => ()
          }
        def save: Callback =
          setErr(None) >> Callback {
            if nameV.trim.isEmpty then ctx.hook8.setState.value(Some("Name is required.")).runNow()
            else if selId.isEmpty && passwordV.trim.isEmpty then
              ctx.hook8.setState.value(Some("Password is required for new users.")).runNow()
            else
              val parts = scala.collection.mutable.ArrayBuffer[(String, Value)]()
              parts += "name" -> Str(nameV.trim)
              parts += "email" -> (if emailV.trim.nonEmpty then Str(emailV.trim) else Null)
              parts += "enabled" -> Bool(enabledV)
              parts += "admin" -> Bool(roleAdminV)
              selId.foreach(id => parts += "id" -> Num(id.toDouble))
              if passwordV.trim.nonEmpty then parts += "password" -> Str(passwordV.trim)
              val body = Obj.from(parts.toSeq)
              creds match
                case None => ()
                case Some(c) =>
                  ApiClient.postJsonParsed("/rest/admin/user/save", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ctx.hook5.setState.value("").runNow()
                      refreshList.runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook8.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook8.setState.value(Some(ex.getMessage)).runNow()
            }
        def deleteSelected: Callback =
          setErr(None) >> Callback {
            selId match
              case None => ctx.hook8.setState.value(Some("Select a user to delete.")).runNow()
              case Some(uid) =>
                if !dom.window.confirm(s"Delete user $uid?") then ()
                else
                  val body = Obj("id" -> Num(uid.toDouble))
                  creds match
                    case None => ()
                    case Some(c) =>
                      ApiClient.postJson("/rest/admin/user/delete", body, Some(c)).onComplete:
                        case Success(Right(_)) =>
                          selectNew.runNow()
                          refreshList.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook8.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook8.setState.value(Some(ex.getMessage)).runNow()
          }
        if !Session.loadAdmin() then
          <.div(
            ^.padding := "1rem",
            <.p("You do not have access to user management."),
            <.p(^.fontSize := "0.9rem", "Sign in as an administrator to use this page.")
          )
        else
          <.div(
            ^.padding := "1rem",
            ^.maxWidth := "48rem",
            <.h2("Users"),
            err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
            if loading then <.p("Loading…")
            else
              TagMod(
                <.div(^.marginBottom := "0.75rem", <.button(^.onClick --> selectNew, "New user")),
                <.table(
                  ^.width := "100%",
                  ^.borderCollapse := "collapse",
                  <.thead(
                    <.tr(<.th(^.textAlign := "left", "Id"), <.th(^.textAlign := "left", "Name"))
                  ),
                  <.tbody(
                    rows.map: (id, nm) =>
                      <.tr(
                        ^.key := id.toString,
                        <.td(id.toString),
                        <.td(
                          <.button(
                            ^.onClick --> selectUser(id),
                            if selId.contains(id) then <.strong(nm) else nm
                          )
                        )
                      )
                    .toIndexedSeq*
                  )
                ),
                <.h3(^.marginTop := "1rem", if selId.isEmpty then "Create user" else s"Edit user ${selId.get}"),
                <.label(^.htmlFor := "adm-n", "Name"),
                <.input(
                  ^.`type` := "text",
                  ^.id := "adm-n",
                  ^.width := "100%",
                  ^.value := nameV,
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook3.setState.value(e.target.value)
                  )
                ),
                <.label(^.htmlFor := "adm-e", "Email"),
                <.input(
                  ^.`type` := "text",
                  ^.id := "adm-e",
                  ^.width := "100%",
                  ^.value := emailV,
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook4.setState.value(e.target.value)
                  )
                ),
                <.label(^.htmlFor := "adm-p", "Password (leave blank to keep unchanged)"),
                <.input(
                  ^.`type` := "password",
                  ^.id := "adm-p",
                  ^.width := "100%",
                  ^.value := passwordV,
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook5.setState.value(e.target.value)
                  )
                ),
                <.div(
                  ^.marginTop := "0.35rem",
                  <.label(
                    <.input(
                      ^.`type` := "checkbox",
                      ^.checked := enabledV,
                      ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                        ctx.hook6.setState.value(e.target.checked)
                      )
                    ),
                    " Enabled"
                  )
                ),
                <.div(
                  ^.marginTop := "0.35rem",
                  <.label(
                    <.input(
                      ^.`type` := "checkbox",
                      ^.checked := roleAdminV,
                      ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                        ctx.hook7.setState.value(e.target.checked)
                      )
                    ),
                    " Admin"
                  )
                ),
                <.div(
                  ^.marginTop := "0.75rem",
                  <.button(^.marginRight := "0.5rem", ^.onClick --> save, "Save"),
                  TagMod.when(selId.isDefined)(<.button(^.onClick --> deleteSelected, "Delete user"))
                )
              )
          )
