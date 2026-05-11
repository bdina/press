package press.backend.feed

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Locale
import org.slf4j.LoggerFactory
import scala.jdk.OptionConverters.*

object ImageHttpFetch:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  val MaxRedirects: Int = 5
  val MaxBodyBytes: Int = 2_000_000

  private val client =
    HttpClient
      .newBuilder()
      .connectTimeout(Duration.ofSeconds(15))
      .followRedirects(HttpClient.Redirect.NEVER)
      .build()

  private def urlForLog(uri: URI): String =
    val s = uri.toString
    if s.length <= 96 then s
    else s.take(93) + "..."

  def fetchImage(url: String): Either[String, (Array[Byte], String)] =
    parseInitialUri(url.trim) match
      case Left(msg) => Left(msg)
      case Right(uri) => getFollowingRedirects(uri, MaxRedirects)

  private def parseInitialUri(trimmed: String): Either[String, URI] =
    if trimmed.isEmpty then Left("invalid URL: empty")
    else
      val uri =
        try URI.create(trimmed)
        catch case _: IllegalArgumentException => return Left("invalid URL: could not parse")
      unsupportedSchemeMessage(uri) match
        case Some(msg) => Left(msg)
        case None => Right(uri)

  private def unsupportedSchemeMessage(uri: URI): Option[String] =
    val s = Option(uri.getScheme).map(_.toLowerCase(Locale.ROOT)).getOrElse("")
    if s == "http" || s == "https" then None
    else if s.isEmpty then Some("unsupported URL scheme: missing scheme; only http and https are allowed")
    else Some(s"unsupported URL scheme: '$s'; only http and https are allowed")

  private def getFollowingRedirects(uri: URI, redirectsRemaining: Int): Either[String, (Array[Byte], String)] =
    val req =
      HttpRequest
        .newBuilder(uri)
        .timeout(Duration.ofSeconds(45))
        .header("User-Agent", "PRESS/0.1 (image-proxy)")
        .GET()
        .build()
    try
      val resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream())
      val code = resp.statusCode()
      if isRedirect(code) then followRedirect(resp, redirectsRemaining)
      else if code >= 200 && code < 300 then
        LimitedBodyReader.readAll(resp.body(), MaxBodyBytes) match
          case Left(msg) =>
            log.debug("imageFetch tooLarge url={} message={}", urlForLog(uri), msg)
            Left(msg)
          case Right(body) =>
            val ct =
              resp.headers().firstValue("Content-Type").toScala.map(_.trim).filter(_.nonEmpty).getOrElse(
                "application/octet-stream"
              )
            val ctl = ct.toLowerCase(Locale.ROOT)
            if ctl.startsWith("image/") then
              log.debug(
                "imageFetch ok status={} bytes={} url={}",
                java.lang.Integer.valueOf(code),
                java.lang.Integer.valueOf(body.length),
                urlForLog(uri)
              )
              Right((body, ct))
            else
              log.debug("imageFetch notImage contentType={} url={}", ct, urlForLog(uri))
              Left(s"response is not an image (content-type: $ct)")
      else
        LimitedBodyReader.discard(resp.body())
        log.debug("imageFetch httpError status={} url={}", java.lang.Integer.valueOf(code), urlForLog(uri))
        Left(s"HTTP request failed with status $code")
    catch
      case e: Exception =>
        log.warn(
          "imageFetch exception url={} message={}",
          urlForLog(uri),
          Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.getClass.getSimpleName)
        )
        Left(Option(e.getMessage).filter(_.nonEmpty).getOrElse("image fetch failed"))

  private def isRedirect(code: Int): Boolean =
    code == 301 || code == 302 || code == 303 || code == 307 || code == 308

  private def followRedirect(
      resp: HttpResponse[java.io.InputStream],
      redirectsRemaining: Int
  ): Either[String, (Array[Byte], String)] =
    LimitedBodyReader.discard(resp.body())
    if redirectsRemaining <= 0 then Left(s"too many HTTP redirects (limit is $MaxRedirects)")
    else
      val priorUri = resp.uri()
      resp.headers().firstValue("Location").toScala match
        case None =>
          Left(s"HTTP redirect (${resp.statusCode()}) missing Location header")
        case Some(rawLoc) =>
          resolveRedirectTarget(priorUri, rawLoc) match
            case Left(msg) => Left(msg)
            case Right(next) => getFollowingRedirects(next, redirectsRemaining - 1)

  private def resolveRedirectTarget(priorUri: URI, rawLocation: String): Either[String, URI] =
    val loc = rawLocation.trim
    if loc.isEmpty then Left("bad redirect target: empty Location header value")
    else
      try
        val resolved = priorUri.resolve(loc)
        unsupportedSchemeMessage(resolved) match
          case Some(msg) => Left(s"bad redirect target: $msg")
          case None => Right(resolved)
      catch case _: IllegalArgumentException =>
        Left("bad redirect target: could not parse Location URL")
