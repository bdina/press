package press.frontend.pages

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom.html
import press.frontend.ApiClient
import press.frontend.ResolvedTheme
import press.frontend.Session
import press.frontend.ThemePreference
import press.frontend.components.ThemeSwitcher
import press.frontend.components.ThemeSwitcherProps
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue

final case class LoginProps(
    initialSetupRequired: Boolean,
    onDone: Callback,
    themePreference: ThemePreference,
    resolvedTheme: ResolvedTheme,
    onSelectTheme: ThemePreference => Callback
)

object LoginPage:
  given Reusability[LoginProps] =
    Reusability.by(p => (p.initialSetupRequired, p.themePreference.storageValue, p.resolvedTheme.attrValue))

  private val msgAuthFailed = "Authentication failed."
  private val msgSignInFailed = "Unable to complete sign-in. Try again."
  private val msgSetupFailed = "Unable to complete setup. Try again."

  private def mapSignInApiError(raw: String): String =
    if ApiClient.isHttpUnauthorized(raw) then msgAuthFailed
    else msgSignInFailed

  private def mapInitialSetupApiError(raw: String): String =
    if ApiClient.isHttpUnauthorized(raw) then msgAuthFailed
    else if raw.startsWith("HTTP 5") then msgSetupFailed
    else raw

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
            val userTrim = name.trim
            def finishOk(): Unit =
              Session.save(userTrim, pass)
              props.onDone.runNow()
            def pullKeyAndFinish(): Unit =
              ApiClient.getJsonBasic("/rest/user/profile", userTrim, pass).foreach:
                case Right(v) =>
                  ApiClient.applyProfileResponse(v)
                  finishOk()
                case Left(msg) =>
                  ctx.hook4.setState.value(Some(mapSignInApiError(msg))).runNow()
            if props.initialSetupRequired then
              Session.clear()
              ApiClient.postInitialSetup(userTrim, pass, email.trim).foreach:
                case Right(_) =>
                  ApiClient.getJsonBasic("/rest/user/settings", userTrim, pass).foreach:
                    case Right(_) => pullKeyAndFinish()
                    case Left(msg) =>
                      ctx.hook4.setState.value(Some(mapSignInApiError(msg))).runNow()
                case Left(msg) =>
                  ctx.hook4.setState.value(Some(mapInitialSetupApiError(msg))).runNow()
            else if userTrim.isEmpty || pass.isEmpty then
              ctx.hook4.setState.value(Some("User and password required.")).runNow()
            else
              Session.clear()
              pullKeyAndFinish()
          }
        <.div(
          ^.className := "press-auth-shell",
          <.div(
            ^.className := "press-auth-theme-bar",
            ThemeSwitcher.component(
              ThemeSwitcherProps(
                preference = props.themePreference,
                resolved = props.resolvedTheme,
                onSelect = props.onSelectTheme,
                compact = true
              )
            )
          ),
          <.div(
            ^.className := "press-auth-card",
            <.p(^.className := "press-auth-brand", "PRESS"),
            <.h2(
              ^.className := "press-auth-title",
              if props.initialSetupRequired then "Create admin" else "Sign in"
            ),
            <.p(
              ^.className := "press-auth-subtitle",
              if props.initialSetupRequired then "Set up your initial administrator account."
              else "Read your subscriptions in one calm workspace."
            ),
            err.fold[TagMod](EmptyVdom)(m => <.p(^.className := "press-alert press-alert-error", m)),
            <.form(
              ^.onSubmit ==> ((e: japgolly.scalajs.react.ReactEventFrom[html.Form]) =>
                Callback(e.preventDefault()) >> submit
              ),
              <.div(
                ^.className := "press-field",
                <.label(^.className := "press-field-label", ^.htmlFor := "press-n", "Name"),
                <.input(
                  ^.`type` := "text",
                  ^.id := "press-n",
                  ^.className := "press-input",
                  ^.placeholder := "Username",
                  ^.value := name,
                  ^.autoComplete := "username",
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook1.setState.value(e.target.value)
                  )
                )
              ),
              <.div(
                ^.className := "press-field",
                <.label(^.className := "press-field-label", ^.htmlFor := "press-p", "Password"),
                <.input(
                  ^.`type` := "password",
                  ^.id := "press-p",
                  ^.className := "press-input",
                  ^.placeholder := "Password",
                  ^.value := pass,
                  ^.autoComplete := "current-password",
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook2.setState.value(e.target.value)
                  )
                )
              ),
              TagMod.when(props.initialSetupRequired):
                <.div(
                  ^.className := "press-field",
                  <.label(^.className := "press-field-label", ^.htmlFor := "press-e", "Email"),
                  <.input(
                    ^.`type` := "email",
                    ^.id := "press-e",
                    ^.className := "press-input",
                    ^.placeholder := "Email",
                    ^.value := email,
                    ^.autoComplete := "email",
                    ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                      ctx.hook3.setState.value(e.target.value)
                    )
                  )
                ),
              <.button(
                ^.`type` := "submit",
                ^.className := "press-btn press-btn-primary press-btn-full",
                ^.marginTop := "0.35rem",
                if props.initialSetupRequired then "Continue" else "Sign in"
              )
            )
          )
        )
