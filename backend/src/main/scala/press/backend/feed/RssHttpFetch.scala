package press.backend.feed

import com.typesafe.config.ConfigFactory
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util.Locale
import org.slf4j.LoggerFactory
import scala.jdk.OptionConverters.*

object RssHttpFetch:
  private val log = LoggerFactory.getLogger(getClass.getName.stripSuffix("$"))
  val MaxRedirects: Int = 5

  final case class FetchedFeed(
      bytes: Array[Byte],
      resolvedUrl: String,
      etag: Option[String] = None,
      lastModified: Option[String] = None
  )

  enum FetchResult:
    case Modified(feed: FetchedFeed)
    case NotModified

  private lazy val defaultMaxFeedBytes: Int =
    val c = ConfigFactory.load()
    if c.hasPath("press.fetch.max-feed-bytes") then c.getInt("press.fetch.max-feed-bytes")
    else 5_242_880

  private def urlForLog(uri: URI): String =
    val base =
      if uri.getRawUserInfo != null then
        val portPart = if uri.getPort >= 0 then s":${uri.getPort}" else ""
        val pathPart = Option(uri.getRawPath).getOrElse("")
        val queryPart = Option(uri.getRawQuery).map("?" + _).getOrElse("")
        s"${Option(uri.getScheme).getOrElse("")}://${Option(uri.getHost).getOrElse("")}$portPart$pathPart$queryPart"
      else uri.toString
    val cleaned = base.map(ch => if ch < ' ' || ch == 127 then ' ' else ch)
    if cleaned.length <= 96 then cleaned
    else cleaned.take(93) + "..."

  private val client =
    HttpClient
      .newBuilder()
      .connectTimeout(Duration.ofSeconds(15))
      .followRedirects(HttpClient.Redirect.NEVER)
      .build()

  def fetch(
      url: String,
      maxFeedBytes: Int = defaultMaxFeedBytes,
      etag: Option[String] = None,
      lastModified: Option[String] = None
  ): Either[String, FetchResult] =
    parseInitialUri(url.trim) match
      case Left(msg) => Left(msg)
      case Right(uri) =>
        getFollowingRedirectsOrDiscover(
          uri,
          MaxRedirects,
          maxFeedBytes,
          allowDiscovery = false,
          etag = etag,
          lastModified = lastModified
        )

  def fetchOrDiscover(
      url: String,
      maxFeedBytes: Int = defaultMaxFeedBytes,
      etag: Option[String] = None,
      lastModified: Option[String] = None
  ): Either[String, FetchResult] =
    parseInitialUri(url.trim) match
      case Left(msg) => Left(msg)
      case Right(uri) =>
        getFollowingRedirectsOrDiscover(
          uri,
          MaxRedirects,
          maxFeedBytes,
          allowDiscovery = true,
          etag = etag,
          lastModified = lastModified
        )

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

  private def getFollowingRedirectsOrDiscover(
      uri: URI,
      redirectsRemaining: Int,
      maxFeedBytes: Int,
      allowDiscovery: Boolean,
      etag: Option[String] = None,
      lastModified: Option[String] = None
  ): Either[String, FetchResult] =
    val reqBuilder =
      HttpRequest
        .newBuilder(uri)
        .timeout(Duration.ofSeconds(45))
        .header("User-Agent", "PRESS/0.1")
        .GET()
    etag.foreach(e => reqBuilder.header("If-None-Match", e))
    lastModified.foreach(lm => reqBuilder.header("If-Modified-Since", lm))
    val req = reqBuilder.build()
    try
      val resp = client.send(req, HttpResponse.BodyHandlers.ofInputStream())
      val code = resp.statusCode()
      if code == 304 then
        LimitedBodyReader.discard(resp.body())
        log.debug("rssFetch notModified status=304 url={}", urlForLog(uri))
        Right(FetchResult.NotModified)
      else if isRedirect(code) then
        followRedirectOrDiscover(
          resp,
          redirectsRemaining,
          maxFeedBytes,
          allowDiscovery,
          etag,
          lastModified
        )
      else if code >= 200 && code < 300 then
        LimitedBodyReader.readAll(resp.body(), maxFeedBytes) match
          case Left(msg) =>
            log.debug("rssFetch tooLarge url={} message={}", urlForLog(uri), msg)
            Left(msg)
          case Right(body) =>
            if isBlankBody(body) then
              log.debug("rssFetch emptyBody status={} url={}", java.lang.Integer.valueOf(code), urlForLog(uri))
              Left("empty response body (not an RSS or Atom feed)")
            else if responseAppearsHtml(resp, body) then
              if allowDiscovery then
                val discovered = FeedDiscovery.discoverFeedUrls(uri, body)
                discovered.headOption match
                  case Some(d) =>
                    log.debug(
                      "rssFetch discovered feed url={} from html={}",
                      d.url,
                      urlForLog(uri)
                    )
                    parseInitialUri(d.url) match
                      case Left(msg) => Left(s"discovered feed URL is invalid: $msg")
                      case Right(nextUri) =>
                        getFollowingRedirectsOrDiscover(
                          nextUri,
                          MaxRedirects,
                          maxFeedBytes,
                          allowDiscovery = false
                        )
                  case None =>
                    log.debug("rssFetch notRss status={} url={}", java.lang.Integer.valueOf(code), urlForLog(uri))
                    Left("response appears to be HTML, not an RSS or Atom feed")
              else
                log.debug("rssFetch notRss status={} url={}", java.lang.Integer.valueOf(code), urlForLog(uri))
                Left("response appears to be HTML, not an RSS or Atom feed")
            else
              log.debug(
                "rssFetch ok status={} bytes={} url={}",
                java.lang.Integer.valueOf(code),
                java.lang.Integer.valueOf(body.length),
                urlForLog(uri)
              )
              val etagOpt = resp.headers().firstValue("ETag").toScala.map(_.trim).filter(_.nonEmpty)
              val lmOpt = resp.headers().firstValue("Last-Modified").toScala.map(_.trim).filter(_.nonEmpty)
              Right(FetchResult.Modified(FetchedFeed(body, uri.toString, etagOpt, lmOpt)))
      else
        LimitedBodyReader.discard(resp.body())
        log.debug("rssFetch httpError status={} url={}", java.lang.Integer.valueOf(code), urlForLog(uri))
        Left(s"HTTP request failed with status $code")
    catch
      case e: Exception =>
        log.warn(
          "rssFetch exception url={} message={}",
          urlForLog(uri),
          Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.getClass.getSimpleName)
        )
        Left(Option(e.getMessage).filter(_.nonEmpty).getOrElse("feed fetch failed"))

  private def isRedirect(code: Int): Boolean =
    code == 301 || code == 302 || code == 303 || code == 307 || code == 308

  private def followRedirectOrDiscover(
      resp: HttpResponse[java.io.InputStream],
      redirectsRemaining: Int,
      maxFeedBytes: Int,
      allowDiscovery: Boolean,
      etag: Option[String],
      lastModified: Option[String]
  ): Either[String, FetchResult] =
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
            case Right(next) =>
              getFollowingRedirectsOrDiscover(
                next,
                redirectsRemaining - 1,
                maxFeedBytes,
                allowDiscovery,
                etag,
                lastModified
              )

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

  private def isBlankBody(body: Array[Byte]): Boolean =
    body.forall(b => b == ' ' || b == '\t' || b == '\r' || b == '\n')

  private def responseAppearsHtml(resp: HttpResponse[?], body: Array[Byte]): Boolean =
    val ct =
      resp.headers().firstValue("Content-Type").toScala.map(_.toLowerCase(Locale.ROOT)).getOrElse("")
    if ct.contains("text/html") || ct.contains("application/xhtml+xml") then true
    else bodySniffLooksLikeHtml(body)

  private def bodySniffLooksLikeHtml(body: Array[Byte]): Boolean =
    if body.length == 0 then false
    else
      val n = body.length.min(2048)
      val prefix = String(body, 0, n, StandardCharsets.UTF_8).trim.toLowerCase(Locale.ROOT)
      if prefix.startsWith("<?xml") then false
      else prefix.startsWith("<!doctype html") || prefix.startsWith("<html")
