package press.frontend

import java.nio.charset.StandardCharsets
import org.scalajs.dom
import scala.collection.mutable
import scala.concurrent.ExecutionContext
import scala.concurrent.Future
import scala.scalajs.js
import scala.scalajs.js.URIUtils
import scala.util.Try
import scala.util.control.NonFatal
import ujson.*

object ApiClient:
  final case class EventSourceHandle(close: () => Unit)

  private val uiEventsSseEventName = "ui-update"

  private def origin: String =
    val l = dom.window.location
    s"${l.protocol}//${l.host}"

  private def basic(user: String, pass: String): String =
    val raw = s"$user:$pass"
    val bytes = raw.getBytes(StandardCharsets.UTF_8)
    val sb = new mutable.StringBuilder
    var i = 0
    while i < bytes.length do
      sb += (bytes(i) & 0xff).toChar
      i += 1
    s"Basic ${dom.window.btoa(sb.toString)}"

  def storeProfileApiKey(body: Value): Unit =
    body.obj.get("apiKey").foreach:
      case Str(s) if s.trim.nonEmpty => Session.saveApiKey(s.trim)
      case _ => ()

  def storeProfileAdmin(body: Value): Unit =
    Session.saveAdmin(body.obj.get("admin").exists(_.bool))

  def applyProfileResponse(body: Value): Unit =
    storeProfileApiKey(body)
    storeProfileAdmin(body)
    Session.savePasswordChangeRequired(body.obj.get("passwordChangeRequired").exists(_.bool))

  def isHttpUnauthorized(errorMessage: String): Boolean =
    errorMessage.startsWith("HTTP 401:")

  private def formatErrorBody(status: Int, body: String): String =
    Try(ujson.read(body)).toOption match
      case Some(o: Obj) =>
        val detail = o.obj.get("error").collect { case Str(s) => s }.getOrElse(body)
        o.obj.get("code").collect { case Str(c) => c } match
          case Some("UNAUTHORIZED") =>
            s"HTTP 401: $detail"
          case Some("FETCH_FAILED") =>
            if detail.startsWith("HTTP ") then
              s"We couldn't load this feed ($detail). Check the URL or try again later."
            else s"We couldn't load this feed: $detail"
          case Some("PARSE_FAILED") =>
            s"This URL doesn't look like a valid RSS or Atom feed. $detail"
          case Some("VALIDATION") => detail
          case Some(other) if other.nonEmpty => s"$detail ($other)"
          case _ => if detail.nonEmpty then detail else s"HTTP $status: $body"
      case _ => s"HTTP $status: $body"

  private def buildHeaders(creds: Option[(String, String)], jsonBody: Boolean): dom.Headers =
    val h = new dom.Headers()
    h.set("Accept", "application/json")
    if jsonBody then h.set("Content-Type", "application/json")
    creds match
      case Some((u, p)) =>
        h.set("Authorization", basic(u, p))
      case None =>
        Session.loadApiKey().foreach: key =>
          h.set("X-Press-Api-Key", key)
    h

  def downloadGet(path: String, creds: Option[(String, String)], filename: String)(using
      ExecutionContext
  ): Future[Either[String, Unit]] =
    val headers = buildHeaders(creds, jsonBody = false)
    headers.delete("Accept")
    headers.set("Accept", "*/*")
    val init =
      js.Dynamic
        .literal(
          method = "GET",
          headers = headers
        )
        .asInstanceOf[dom.RequestInit]
    dom.fetch(s"$origin$path", init).toFuture.flatMap: resp =>
      if !resp.ok then resp.text().toFuture.map(t => Left(formatErrorBody(resp.status, t)))
      else
        resp.blob().toFuture.map: blob =>
          val url = dom.URL.createObjectURL(blob)
          val a = dom.document.createElement("a").asInstanceOf[dom.html.Anchor]
          a.href = url
          a.download = filename
          dom.document.body.appendChild(a)
          a.click()
          dom.document.body.removeChild(a)
          dom.URL.revokeObjectURL(url)
          Right(())

  def postMultipartFile(
      path: String,
      file: dom.File,
      creds: Option[(String, String)]
  )(using ExecutionContext): Future[Either[String, Unit]] =
    val fd = new dom.FormData()
    fd.append("file", file)
    val headers = new dom.Headers()
    headers.set("Accept", "application/json")
    creds match
      case Some((u, p)) =>
        headers.set("Authorization", basic(u, p))
      case None =>
        Session.loadApiKey().foreach: key =>
          headers.set("X-Press-Api-Key", key)
    val init =
      js.Dynamic
        .literal(
          method = "POST",
          headers = headers,
          body = fd
        )
        .asInstanceOf[dom.RequestInit]
    dom.fetch(s"$origin$path", init).toFuture.flatMap: resp =>
      if resp.ok then Future.successful(Right(()))
      else resp.text().toFuture.map(t => Left(formatErrorBody(resp.status, t)))

  def getIgnoreBody(path: String, creds: Option[(String, String)])(using ExecutionContext): Future[Either[String, Unit]] =
    val headers = buildHeaders(creds, jsonBody = false)
    val init =
      js.Dynamic
        .literal(
          method = "GET",
          headers = headers
        )
        .asInstanceOf[dom.RequestInit]
    dom.fetch(s"$origin$path", init).toFuture.flatMap: resp =>
      if resp.ok then Future.successful(Right(()))
      else resp.text().toFuture.map(t => Left(formatErrorBody(resp.status, t)))

  def getJson(path: String, creds: Option[(String, String)])(using ExecutionContext): Future[Either[String, Value]] =
    val headers = buildHeaders(creds, jsonBody = false)
    val init =
      js.Dynamic
        .literal(
          method = "GET",
          headers = headers
        )
        .asInstanceOf[dom.RequestInit]
    dom.fetch(s"$origin$path", init).toFuture.flatMap: resp =>
      resp.text().toFuture.map: t =>
        if resp.ok then Try(ujson.read(t)).fold(ex => Left(ex.getMessage), v => Right(v))
        else Left(formatErrorBody(resp.status, t))

  def postJson(path: String, payload: Value, creds: Option[(String, String)])(using
      ExecutionContext
  ): Future[Either[String, Unit]] =
    val headers = buildHeaders(creds, jsonBody = true)
    val init =
      js.Dynamic
        .literal(
          method = "POST",
          headers = headers,
          body = ujson.write(payload)
        )
        .asInstanceOf[dom.RequestInit]
    dom.fetch(s"$origin$path", init).toFuture.flatMap: resp =>
      if resp.ok then Future.successful(Right(()))
      else resp.text().toFuture.map(t => Left(formatErrorBody(resp.status, t)))

  def postJsonParsed(path: String, payload: Value, creds: Option[(String, String)])(using
      ExecutionContext
  ): Future[Either[String, Value]] =
    val headers = buildHeaders(creds, jsonBody = true)
    val init =
      js.Dynamic
        .literal(
          method = "POST",
          headers = headers,
          body = ujson.write(payload)
        )
        .asInstanceOf[dom.RequestInit]
    dom.fetch(s"$origin$path", init).toFuture.flatMap: resp =>
      resp.text().toFuture.map: t =>
        if resp.ok then Try(ujson.read(t)).fold(ex => Left(ex.getMessage), v => Right(v))
        else Left(formatErrorBody(resp.status, t))

  def postEmpty(path: String, creds: Option[(String, String)])(using ExecutionContext): Future[Either[String, Unit]] =
    postJson(path, ujson.Obj(), creds)

  def postInitialSetup(name: String, password: String, email: String)(using ExecutionContext): Future[Either[String, Unit]] =
    val body = ujson.Obj("name" -> name, "password" -> password, "email" -> email)
    postJson("/rest/user/initialSetup", body, None)

  def issueUiEventsToken(creds: Option[(String, String)])(using ExecutionContext): Future[Either[String, String]] =
    postJsonParsed("/rest/user/events/token", ujson.Obj(), creds).map:
      case Left(err) => Left(err)
      case Right(body) =>
        body.obj.get("token") match
          case Some(Str(token)) if token.trim.nonEmpty => Right(token.trim)
          case _ => Left("Could not obtain realtime token.")

  def openUiEvents(
      token: String,
      onMessage: String => Unit,
      onError: () => Unit
  ): Either[String, EventSourceHandle] =
    try
      val ctor = js.Dynamic.global.EventSource
      if js.isUndefined(ctor) then Left("EventSource is not available in this browser.")
      else
        val es =
          new dom.EventSource(s"$origin/rest/ui/events?token=${URIUtils.encodeURIComponent(token)}")
        val onUiUpdate: js.Function1[dom.Event, Unit] = (e: dom.Event) =>
          val me = e.asInstanceOf[dom.MessageEvent]
          onMessage(Option(me.data).map(_.toString).getOrElse(""))
        es.addEventListener(uiEventsSseEventName, onUiUpdate)
        es.onerror = (_: dom.Event) => onError()
        Right(
          EventSourceHandle(() =>
            es.removeEventListener(uiEventsSseEventName, onUiUpdate)
            es.close()
            ()
          )
        )
    catch
      case NonFatal(ex) => Left(ex.getMessage)
