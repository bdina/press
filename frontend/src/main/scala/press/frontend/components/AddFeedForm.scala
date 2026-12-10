package press.frontend.components

import japgolly.scalajs.react.ReactEventFrom
import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom.html
import press.frontend.ApiClient
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success
import ujson.*

final case class AddFeedProps(onDone: Callback, onUnauthorized: Callback)

object AddFeedForm:
  given Reusability[AddFeedProps] = Reusability.always

  private[frontend] def formatFetchError(attemptedUrl: String, message: String): String =
    val cleanUrl = attemptedUrl.trim
    val cleanMsg = message.trim
    if cleanUrl.isEmpty || cleanMsg.contains(cleanUrl) then cleanMsg
    else if cleanMsg.startsWith("We couldn't load this feed") then
      s"We couldn't load $cleanUrl${cleanMsg.stripPrefix("We couldn't load this feed")}"
    else if cleanMsg.startsWith("This URL doesn't look like") then
      s"$cleanUrl${cleanMsg.stripPrefix("This URL")}"
    else s"$cleanMsg ($cleanUrl)"

  val component =
    ScalaFn
      .withHooks[AddFeedProps]
      .useState("")
      .useState("")
      .useState(Option.empty[String])
      .useState(false)
      .render: ctx =>
        val props = ctx.props
        val title = ctx.hook1.value
        val url = ctx.hook2.value
        val err = ctx.hook3.value
        val busy = ctx.hook4.value
        def submit: Callback =
          if busy then Callback.empty
          else
            ctx.hook3.setState(None) >> Callback {
              Session.load() match
                case None => ()
                case Some(c) =>
                  val urlTrim = url.trim
                  if urlTrim.isEmpty then
                    ctx.hook3.setState.value(Some("Enter a feed URL.")).runNow()
                  else
                    ctx.hook4.setState.value(true).runNow()
                    val fetchPayload = Obj("url" -> urlTrim)
                    ApiClient.postJsonParsed("/rest/feed/fetch", fetchPayload, Some(c)).onComplete:
                      case Failure(ex) =>
                        ctx.hook4.setState.value(false).runNow()
                        val detail = Option(ex.getMessage).map(_.trim).filter(_.nonEmpty).getOrElse("Request failed.")
                        ctx.hook3.setState.value(Some(formatFetchError(urlTrim, detail))).runNow()
                      case Success(Left(msg)) =>
                        ctx.hook4.setState.value(false).runNow()
                        if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                        else ctx.hook3.setState.value(Some(formatFetchError(urlTrim, msg))).runNow()
                      case Success(Right(info)) =>
                        val discovered = info.obj.get("title").collect { case Str(s) if s.trim.nonEmpty => s.trim }
                        val subscribeTitle =
                          val typed = title.trim
                          if typed.nonEmpty then typed
                          else discovered.getOrElse(urlTrim)
                        val resolvedUrl =
                          info.obj.get("url").collect { case Str(s) if s.trim.nonEmpty => s.trim }.getOrElse(urlTrim)
                        val subPayload = Obj("title" -> subscribeTitle, "url" -> resolvedUrl)
                        ApiClient.postJson("/rest/feed/subscribe", subPayload, Some(c)).onComplete:
                          case Success(Right(_)) =>
                            ctx.hook4.setState.value(false).runNow()
                            ctx.hook1.setState.value("").runNow()
                            ctx.hook2.setState.value("").runNow()
                            props.onDone.runNow()
                          case Success(Left(msg)) =>
                            ctx.hook4.setState.value(false).runNow()
                            if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                            else ctx.hook3.setState.value(Some(formatFetchError(resolvedUrl, msg))).runNow()
                          case Failure(ex) =>
                            ctx.hook4.setState.value(false).runNow()
                            val detail = Option(ex.getMessage).map(_.trim).filter(_.nonEmpty).getOrElse("Request failed.")
                            ctx.hook3.setState.value(Some(formatFetchError(resolvedUrl, detail))).runNow()
            }
        <.form(
          ^.onSubmit ==> ((e: ReactEventFrom[html.Form]) =>
            Callback(e.preventDefault()) >> submit
          ),
          err.fold[TagMod](EmptyVdom)(m => <.p(^.className := "press-alert press-alert-error", m)),
          <.div(
            ^.className := "press-field",
            <.input(
              ^.`type` := "text",
              ^.className := "press-input",
              ^.placeholder := "Title (optional)",
              ^.value := title,
              ^.autoComplete := "off",
              ^.disabled := busy,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                ctx.hook1.setState.value(e.target.value)
              )
            )
          ),
          <.div(
            ^.className := "press-field",
            <.input(
              ^.`type` := "text",
              VdomAttr("inputMode") := "url",
              ^.className := "press-input",
              ^.placeholder := "https://…/feed.xml",
              ^.value := url,
              ^.autoComplete := "off",
              ^.spellCheck := false,
              ^.disabled := busy,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                ctx.hook2.setState.value(e.target.value)
              )
            )
          ),
          <.button(
            ^.`type` := "submit",
            ^.className := "press-btn press-btn-primary",
            ^.disabled := busy,
            if busy then "Subscribing…" else "Subscribe"
          )
        )
