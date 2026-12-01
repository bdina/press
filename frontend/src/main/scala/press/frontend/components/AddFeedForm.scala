package press.frontend.components

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import press.frontend.ApiClient
import press.frontend.Session
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import ujson.*

final case class AddFeedProps(onDone: Callback, onUnauthorized: Callback)

object AddFeedForm:
  given Reusability[AddFeedProps] = Reusability.always

  val component =
    ScalaFn
      .withHooks[AddFeedProps]
      .useState("")
      .useState("")
      .useState(Option.empty[String])
      .render: ctx =>
        val props = ctx.props
        val title = ctx.hook1.value
        val url = ctx.hook2.value
        val err = ctx.hook3.value
        def submit: Callback =
          ctx.hook3.setState(None) >> Callback {
            Session.load() match
              case None => ()
              case Some(c) =>
                val urlTrim = url.trim
                if urlTrim.isEmpty then
                  ctx.hook3.setState.value(Some("Enter a feed URL.")).runNow()
                else
                  val fetchPayload = Obj("url" -> urlTrim)
                  ApiClient.postJsonParsed("/rest/feed/fetch", fetchPayload, Some(c)).foreach:
                    case Left(msg) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook3.setState.value(Some(msg)).runNow()
                    case Right(info) =>
                      val discovered = info.obj.get("title").collect { case Str(s) if s.trim.nonEmpty => s.trim }
                      val subscribeTitle =
                        val typed = title.trim
                        if typed.nonEmpty then typed
                        else discovered.getOrElse(urlTrim)
                      val resolvedUrl =
                        info.obj.get("url").collect { case Str(s) if s.trim.nonEmpty => s.trim }.getOrElse(urlTrim)
                      val subPayload = Obj("title" -> subscribeTitle, "url" -> resolvedUrl)
                      ApiClient.postJson("/rest/feed/subscribe", subPayload, Some(c)).foreach:
                        case Right(_) =>
                          ctx.hook1.setState.value("").runNow()
                          ctx.hook2.setState.value("").runNow()
                          props.onDone.runNow()
                        case Left(msg) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook3.setState.value(Some(msg)).runNow()
          }
        <.div(
          err.fold[TagMod](EmptyVdom)(m => <.p(^.className := "press-alert press-alert-error", m)),
          <.div(
            ^.className := "press-field",
            <.input(
              ^.`type` := "text",
              ^.className := "press-input",
              ^.placeholder := "Title (optional)",
              ^.value := title,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                ctx.hook1.setState.value(e.target.value)
              )
            )
          ),
          <.div(
            ^.className := "press-field",
            <.input(
              ^.`type` := "url",
              ^.className := "press-input",
              ^.placeholder := "https://…/feed.xml",
              ^.value := url,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                ctx.hook2.setState.value(e.target.value)
              )
            )
          ),
          <.button(
            ^.`type` := "button",
            ^.className := "press-btn press-btn-primary",
            ^.onClick --> submit,
            "Subscribe"
          )
        )
