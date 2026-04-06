package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import press.frontend.ApiClient
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

final case class LoginProps(initialSetupRequired: Boolean, onDone: Callback)

object LoginPage:
  given Reusability[LoginProps] = Reusability.by(_.initialSetupRequired)

  val component =
    ScalaFn
      .withHooks[LoginProps]
      .useState("")
      .useState("")
      .useState("")
      .useState(Option.empty[String])
      .render: ctx =>
        val props = ctx.props
        val name = ctx.hook1.value
        val pass = ctx.hook2.value
        val email = ctx.hook3.value
        val err = ctx.hook4.value
        def submit: Callback =
          ctx.hook4.setState(None) >> Callback {
            val finishOk: Unit =
              Session.save(name.trim, pass)
              props.onDone.runNow()
            def pullKeyAndFinish(): Unit =
              ApiClient.getJson("/rest/user/profile", Some((name.trim, pass))).foreach:
                case Right(v) =>
                  ApiClient.storeProfileApiKey(v)
                  ApiClient.storeProfileAdmin(v)
                  finishOk
                case Left(msg) => ctx.hook4.setState.value(Some(msg)).runNow()
            if props.initialSetupRequired then
              ApiClient.postInitialSetup(name.trim, pass, email.trim).foreach:
                case Right(_) =>
                  ApiClient.getJson("/rest/user/settings", Some((name.trim, pass))).foreach:
                    case Right(_) => pullKeyAndFinish()
                    case Left(msg) => ctx.hook4.setState.value(Some(msg)).runNow()
                case Left(msg) => ctx.hook4.setState.value(Some(msg)).runNow()
            else if name.trim.isEmpty || pass.isEmpty then
              ctx.hook4.setState.value(Some("User and password required.")).runNow()
            else
              ApiClient.getJson("/rest/user/settings", Some((name.trim, pass))).foreach:
                case Right(_) => pullKeyAndFinish()
                case Left(msg) => ctx.hook4.setState.value(Some(msg)).runNow()
          }
        <.div(
          ^.padding := "1rem",
          ^.maxWidth := "28rem",
          <.h2(if props.initialSetupRequired then "Create admin" else "Sign in"),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
          <.label(^.htmlFor := "press-n", "Name"),
          <.input(
            ^.`type` := "text",
            ^.id := "press-n",
            ^.placeholder := "Username",
            ^.value := name,
            ^.width := "100%",
            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
              ctx.hook1.setState.value(e.target.value)
            )
          ),
          <.label(^.htmlFor := "press-p", "Password"),
          <.input(
            ^.`type` := "password",
            ^.id := "press-p",
            ^.placeholder := "Password",
            ^.value := pass,
            ^.width := "100%",
            ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
              ctx.hook2.setState.value(e.target.value)
            )
          ),
          TagMod.when(props.initialSetupRequired):
            <.div(
              <.label(^.htmlFor := "press-e", "Email"),
              <.input(
                ^.`type` := "email",
                ^.id := "press-e",
                ^.placeholder := "Email",
                ^.value := email,
                ^.width := "100%",
                ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                  ctx.hook3.setState.value(e.target.value)
                )
              )
            ),
          <.button(^.marginTop := "0.75rem", ^.onClick --> submit, "Continue")
        )
