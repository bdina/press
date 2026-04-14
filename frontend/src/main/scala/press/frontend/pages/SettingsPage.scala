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

final case class SettingsProps(onBack: Callback, onUnauthorized: Callback)

object SettingsPage:
  given Reusability[SettingsProps] = Reusability.always

  private def creds: Option[(String, String)] = Session.load()

  private def withReadingMode(body: Value, mode: String): Value =
    val cp = read(write(body))
    cp.obj.update("readingMode", Str(mode))
    cp

  private def withInt(body: Value, key: String, value: Int): Value =
    val cp = read(write(body))
    cp.obj.update(key, Num(value))
    cp

  private def withBool(body: Value, key: String, value: Boolean): Value =
    val cp = read(write(body))
    cp.obj.update(key, Bool(value))
    cp

  private def withTreeRootLabel(body: Value, labelTrimmed: String): Value =
    val cp = read(write(body))
    if labelTrimmed.isEmpty then cp.obj.update("treeRootLabel", Null)
    else cp.obj.update("treeRootLabel", Str(labelTrimmed))
    cp

  val component =
    ScalaFn
      .withHooks[SettingsProps]
      .useState(Option.empty[Value])
      .useState("UNREAD")
      .useState(Option.empty[String])
      .useState(false)
      .useState("2")
      .useState("2000")
      .useState(true)
      .useState(false)
      .useState("")
      .useState(Option.empty[String])
      .useState(Option.empty[String])
      .useState("")
      .useEffectOnMountBy { ctx =>
        Callback {
          creds match
            case None => ()
            case Some(c) =>
              ctx.hook4.setState.value(true).runNow()
              ApiClient.getJson("/rest/user/profile", Some(c)).onComplete:
                case Success(Right(pv)) =>
                  pv.obj.get("readerApiPasswordConfigured").collect { case Bool(b) => b }.foreach: b =>
                    ctx.hook8.setState.value(b).runNow()
                case Success(Left(_)) | Failure(_) => ()
              ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                case Success(Right(v)) =>
                  ctx.hook1.setState(Some(v)).runNow()
                  v.obj.get("readingMode").collect { case Str(s) if s.nonEmpty => s }.foreach: rm =>
                    ctx.hook2.setState.value(rm).runNow()
                  v.obj.get("previewAutoReadDelaySeconds").collect { case Num(n) => n.toInt }.foreach: sec =>
                    ctx.hook5.setState.value(sec.toString).runNow()
                  v.obj.get("previewMaxChars").collect { case Num(n) => n.toInt }.foreach: chars =>
                    ctx.hook6.setState.value(chars.toString).runNow()
                  v.obj.get("previewIncludeImages").collect { case Bool(b) => b }.foreach: inc =>
                    ctx.hook7.setState.value(inc).runNow()
                  v.obj.get("treeRootLabel").collect { case Str(s) => s }.foreach: lab =>
                    ctx.hook12.setState.value(lab).runNow()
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
        val dwellSeconds = ctx.hook5.value
        val previewMaxChars = ctx.hook6.value
        val previewIncludeImages = ctx.hook7.value
        val readerConfigured = ctx.hook8.value
        val readerCur = ctx.hook9.value
        val readerShownSecret = ctx.hook10.value
        val readerMsg = ctx.hook11.value
        val treeRootLabel = ctx.hook12.value
        val greaderBase =
          s"${dom.window.location.origin.replaceAll("/$$", "")}/api/greader.php"
        def setMode(m: String): Callback = ctx.hook2.setState.value(m)
        def save: Callback =
          ctx.hook3.setState(None) >> Callback {
            val dwellParsed = dwellSeconds.trim.toIntOption
            val previewParsed = previewMaxChars.trim.toIntOption
            if dwellParsed.isEmpty || dwellParsed.exists(_ < 1) then
              ctx.hook3.setState.value(Some("Dwell seconds must be a number >= 1.")).runNow()
            else if previewParsed.isEmpty || previewParsed.exists(_ < 100) then
              ctx.hook3.setState.value(Some("Preview max chars must be a number >= 100.")).runNow()
            else
              creds match
                case None => ()
                case Some(c) =>
                  loaded match
                    case None => ctx.hook3.setState.value(Some("Nothing to save.")).runNow()
                    case Some(body) =>
                      val payload =
                        withTreeRootLabel(
                          withBool(
                            withInt(
                              withInt(
                                withReadingMode(body, readingMode),
                                "previewAutoReadDelaySeconds",
                                dwellParsed.get
                              ),
                              "previewMaxChars",
                              previewParsed.get
                            ),
                            "previewIncludeImages",
                            previewIncludeImages
                          ),
                          treeRootLabel.trim
                        )
                      ApiClient.postJson("/rest/user/settings", payload, Some(c)).onComplete:
                        case Success(Right(_)) => props.onBack.runNow()
                        case Success(Left(msg)) =>
                          if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                          else ctx.hook3.setState.value(Some(msg)).runNow()
                        case Failure(_) => ()
          }
        def generateReaderApi: Callback =
          ctx.hook11.setState(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                if readerCur.trim.isEmpty then ctx.hook11.setState.value(Some("Enter your login password.")).runNow()
                else
                  val body = Obj(
                    "currentPassword" -> Str(readerCur),
                    "generateReaderApiPassword" -> Bool(true)
                  )
                  ApiClient.postJsonParsed("/rest/user/profile", body, Some(c)).onComplete:
                    case Success(Right(resp)) =>
                      ctx.hook8.setState.value(true).runNow()
                      ctx.hook9.setState.value("").runNow()
                      resp.obj
                        .get("readerApiPassword")
                        .collect { case Str(s) if s.nonEmpty => s } match
                        case Some(secret) =>
                          ctx.hook10.setState.value(Some(secret)).runNow()
                          ctx.hook11
                            .setState
                            .value(
                              Some(
                                "Reader API password generated. Copy it now — it is shown only once."
                              )
                            )
                            .runNow()
                        case None =>
                          ctx.hook10.setState.value(None).runNow()
                          ctx.hook11.setState.value(Some("Reader API password was updated.")).runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook11.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook11.setState.value(Some(ex.getMessage)).runNow()
          }
        def clearReaderApi: Callback =
          ctx.hook11.setState(None) >> Callback {
            creds match
              case None => ()
              case Some(c) =>
                if readerCur.trim.isEmpty then ctx.hook11.setState.value(Some("Enter your login password to clear.")).runNow()
                else if !dom.window.confirm("Remove Reader API password? NetNewsWire will stop working until you set a new one.")
                then ()
                else
                  val body = Obj(
                    "currentPassword" -> Str(readerCur),
                    "clearReaderApiPassword" -> Bool(true)
                  )
                  ApiClient.postJsonParsed("/rest/user/profile", body, Some(c)).onComplete:
                    case Success(Right(_)) =>
                      ctx.hook8.setState.value(false).runNow()
                      ctx.hook9.setState.value("").runNow()
                      ctx.hook10.setState.value(None).runNow()
                      ctx.hook11.setState.value(Some("Reader API password removed.")).runNow()
                    case Success(Left(msg)) =>
                      if ApiClient.isHttpUnauthorized(msg) then props.onUnauthorized.runNow()
                      else ctx.hook11.setState.value(Some(msg)).runNow()
                    case Failure(ex) => ctx.hook11.setState.value(Some(ex.getMessage)).runNow()
          }
        def dismissReaderSecret: Callback =
          ctx.hook10.setState(None)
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
              <.label(^.display := "block", ^.marginBottom := "0.35rem", "Auto-mark as read delay (seconds)"),
              <.input(
                ^.`type` := "number",
                ^.min := "1",
                ^.value := dwellSeconds,
                ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                  ctx.hook5.setState.value(e.target.value)
                )
              ),
              <.label(^.display := "block", ^.margin := "0.5rem 0 0.35rem", "Preview max characters"),
              <.input(
                ^.`type` := "number",
                ^.min := "100",
                ^.value := previewMaxChars,
                ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                  ctx.hook6.setState.value(e.target.value)
                )
              ),
              <.label(
                ^.display := "block",
                ^.margin := "0.5rem 0",
                <.input(
                  ^.`type` := "checkbox",
                  ^.checked := previewIncludeImages,
                  ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                    ctx.hook7.setState.value(e.target.checked)
                  )
                ),
                " Include images in preview"
              ),
              <.label(^.display := "block", ^.margin := "0.5rem 0 0.35rem", "Root folder label (reader)"),
              <.input(
                ^.`type` := "text",
                ^.width := "100%",
                ^.placeholder := "Press",
                ^.value := treeRootLabel,
                ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                  ctx.hook12.setState.value(e.target.value)
                )
              ),
              <.p(^.fontSize := "0.85rem", ^.color := "#555", ^.margin := "0.35rem 0 0", "Leave empty for the default name."),
              <.hr(^.margin := "1.25rem 0"),
              <.h3(^.fontSize := "1.1rem", "NetNewsWire (FreshRSS-compatible API)"),
              readerMsg.fold[TagMod](EmptyVdom)(m =>
                <.p(
                  ^.color := (
                    if m.contains("removed") || m.contains("generated") || m.contains("updated") then "green"
                    else "crimson"
                  ),
                  m
                )
              ),
              readerShownSecret.fold[TagMod](EmptyVdom)(secret =>
                TagMod(
                  <.p(^.fontSize := "0.9rem", ^.fontWeight := "bold", "Copy now — this is shown only once."),
                  <.input(
                    ^.readOnly := true,
                    ^.`type` := "text",
                    ^.width := "100%",
                    ^.value := secret,
                    ^.onClick ==> ((e: japgolly.scalajs.react.ReactEventFromInput) => Callback(e.target.select())),
                    ^.marginBottom := "0.35rem"
                  ),
                  <.button(^.onClick --> dismissReaderSecret, "Dismiss")
                )
              ),
              <.p(^.fontSize := "0.9rem", "Status: ", if readerConfigured then "configured" else "not set"),
              <.p(^.fontSize := "0.85rem", ^.wordBreak := "break-all", "In NetNewsWire: Add Account → FreshRSS. API URL: ", greaderBase),
              <.label(^.display := "block", ^.marginBottom := "0.35rem", "Your login password (for verification)"),
              <.input(
                ^.`type` := "password",
                ^.width := "100%",
                ^.value := readerCur,
                ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                  ctx.hook9.setState.value(e.target.value)
                )
              ),
              <.div(
                ^.marginTop := "0.5rem",
                <.button(
                  ^.marginRight := "0.5rem",
                  ^.onClick --> generateReaderApi,
                  if readerConfigured then "Regenerate Reader API password" else "Generate Reader API password"
                ),
                <.button(^.onClick --> clearReaderApi, "Clear Reader API password")
              ),
              <.hr(^.margin := "1.25rem 0"),
              <.button(^.marginRight := "0.5rem", ^.onClick --> save, "Save"),
              <.button(^.onClick --> props.onBack, "Cancel")
            )
        )
