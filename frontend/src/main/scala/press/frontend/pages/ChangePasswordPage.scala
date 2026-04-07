package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import press.frontend.ApiClient
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class ChangePasswordProps(onDone: Callback, onUnauthorized: Callback)

object ChangePasswordPage:
  given Reusability[ChangePasswordProps] = Reusability.always

  val component =
    ScalaFn
      .withHooks[ChangePasswordProps]
      .useState("")
      .useState("")
      .useState("")
      .useState(Option.empty[String])
      .render: ctx =>
        val props = ctx.props
        val cur = ctx.hook1.value
        val nw = ctx.hook2.value
        val again = ctx.hook3.value
        val err = ctx.hook4.value
        def setErr(m: Option[String]): Callback = ctx.hook4.setState.value(m)
        val creds = Session.load()
        def submit: Callback =
          setErr(None) >> Callback {
            if nw != again then ctx.hook4.setState.value(Some("New password fields do not match.")).runNow()
            else if nw.trim.isEmpty then ctx.hook4.setState.value(Some("Choose a new password.")).runNow()
            else
              creds match
                case None => props.onUnauthorized.runNow()
                case Some(c) =>
                  val body =
                    Obj("currentPassword" -> Str(cur), "newPassword" -> Str(nw.trim))
                  ApiClient.postJson("/rest/user/profile", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ApiClient.getJson("/rest/user/profile", Some(c)).onComplete:
                        case Success(Right(v)) =>
                          ApiClient.applyProfileResponse(v)
                          props.onDone.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook4.setState.value(Some(msg)).runNow()
                        case Failure(ex) => ctx.hook4.setState.value(Some(ex.getMessage)).runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook4.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook4.setState.value(Some(ex.getMessage)).runNow()
          }
        <.div(
          ^.padding := "1rem",
          ^.maxWidth := "28rem",
          <.h2("Change password"),
          <.p(
            ^.fontSize := "0.95rem",
            "Your password was marked for reset. Enter your current password and choose a new one."
          ),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
          <.label(^.htmlFor := "cp-cur", "Current password"),
          <.input(
            ^.`type` := "password",
            ^.id := "cp-cur",
            ^.width := "100%",
            ^.value := cur,
            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
              ctx.hook1.setState.value(e.target.value)
            )
          ),
          <.label(^.htmlFor := "cp-nw", "New password"),
          <.input(
            ^.`type` := "password",
            ^.id := "cp-nw",
            ^.width := "100%",
            ^.value := nw,
            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
              ctx.hook2.setState.value(e.target.value)
            )
          ),
          <.label(^.htmlFor := "cp-ag", "Confirm new password"),
          <.input(
            ^.`type` := "password",
            ^.id := "cp-ag",
            ^.width := "100%",
            ^.value := again,
            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
              ctx.hook3.setState.value(e.target.value)
            )
          ),
          <.div(
            ^.marginTop := "0.75rem",
            <.button(^.marginRight := "0.5rem", ^.onClick --> submit, "Update password"),
            <.button(^.onClick --> props.onUnauthorized, "Sign out")
          )
        )
