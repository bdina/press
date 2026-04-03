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

final case class SettingsProps(onBack: Callback, onUnauthorized: Callback)

object SettingsPage:
  given Reusability[SettingsProps] = Reusability.always

  private def creds: Option[(String, String)] = Session.load()

  private def withReadingMode(body: Value, mode: String): Value =
    val cp = read(write(body))
    cp.obj.update("readingMode", Str(mode))
    cp

  val component =
    ScalaFn
      .withHooks[SettingsProps]
      .useState(Option.empty[Value])
      .useState("ALL")
      .useState(Option.empty[String])
      .useState(false)
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook4.setState.value(true).runNow()
              ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState(Some(v)).runNow()
                  v.obj.get("readingMode").collect { case Str(s) if s.nonEmpty => s }.foreach: rm =>
                    ctx.hook2.setState.value(rm).runNow()
                  ctx.hook4.setState.value(false).runNow()
                case Success(Left(msg)) =>
                  ctx.hook4.setState.value(false).runNow()
                  if ApiClient.isHttpUnauthorized(msg) then ctx.props.onUnauthorized.runNow()
                  else ctx.hook3.setState.value(Some(msg)).runNow()
                case Failure(_) =>
                  ctx.hook4.setState.value(false).runNow()
        }
      }
      .render: ctx =>
        val props = ctx.props
        val loaded = ctx.hook1.value
        val readingMode = ctx.hook2.value
        val err = ctx.hook3.value
        val loading = ctx.hook4.value
        def setMode(m: String): Callback = ctx.hook2.setState.value(m)
        def save: Callback =
          ctx.hook3.setState(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                loaded match
                  case None => ctx.hook3.setState.value(Some("Nothing to save.")).runNow()
                  case Some(body) =>
                    val payload = withReadingMode(body, readingMode)
                    ApiClient.postJson("/rest/user/settings", payload, Some(c)).onComplete:
                      case Success(Right(_)) => props.onBack.runNow()
                      case Success(Left(msg)) =>
                        if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                        else ctx.hook3.setState.value(Some(msg)).runNow()
                      case Failure(_) => ()
          }
        <.div(
          ^.padding := "1rem",
          ^.maxWidth := "32rem",
          <.h2("Settings"),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.color := "crimson", m)),
          if loading then <.p("Loading…")
          else
            TagMod(
              <.p("Default reading filter for the reader (matches server reading mode)."),
              <.div(
                ^.marginBottom := "0.75rem",
                <.span("Reading mode: "),
                <.button(
                  ^.marginRight := "0.35rem",
                  ^.onClick --> setMode("ALL"),
                  if readingMode == "ALL" then <.strong("All entries") else "All entries"
                ),
                <.button(
                  ^.onClick --> setMode("UNREAD"),
                  if readingMode == "UNREAD" then <.strong("Unread only") else "Unread only"
                )
              ),
              <.button(^.marginRight := "0.5rem", ^.onClick --> save, "Save"),
              <.button(^.onClick --> props.onBack, "Cancel")
            )
        )
