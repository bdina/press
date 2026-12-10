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
  private val MaxDiscoveryCandidates: Int = 3
  private val DefaultRequestTimeout: Duration = Duration.ofSeconds(45)
  private val ProbeRequestTimeout: Duration = Duration.ofSeconds(5)
  private val DiscoveryBudgetNanos: Long = Duration.ofSeconds(15).toNanos
  private val SchemePrefixPattern = """^[a-zA-Z][a-zA-Z0-9+.\-]*:.*""".r

  final case class FetchedFeed(
      bytes: Array[Byte],
      resolvedUrl: String,
      etag: Option[String] = None,
      lastModified: Option[String] = None,
      titleHint: Option[String] = None
  )

  enum FetchResult:
    case Modified(feed: FetchedFeed)
    case NotModified

  private enum DirectOutcome:
    case NotModified
    case Body(bytes: Array[Byte], resolvedUri: URI, etag: Option[String], lastModified: Option[String])
    case Html(bytes: Array[Byte], resolvedUri: URI)
    case EmptyBody(resolvedUri: URI)
    case HttpError(status: Int, resolvedUri: URI)
    case Failed(message: String)

  def normalizeDiscoveryUrl(raw: String): String =
    val trimmed = raw.trim
    if trimmed.isEmpty then ""
    else if SchemePrefixPattern.matches(trimmed) then trimmed
    else if trimmed.startsWith("//") then s"https:$trimmed"
    else s"https://$trimmed"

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
        directFetchFollowingRedirects(
          uri,
          MaxRedirects,
          maxFeedBytes,
          DefaultRequestTimeout,
          etag = etag,
          lastModified = lastModified
        ) match
          case DirectOutcome.NotModified => Right(FetchResult.NotModified)
          case DirectOutcome.Body(bytes, finalUri, et, lm) =>
            Right(FetchResult.Modified(FetchedFeed(bytes, finalUri.toString, et, lm)))
          case DirectOutcome.Html(_, finalUri) =>
            log.debug("rssFetch notRss url={}", urlForLog(finalUri))
            Left("response appears to be HTML, not an RSS or Atom feed")
          case DirectOutcome.EmptyBody(finalUri) =>
            log.debug("rssFetch emptyBody url={}", urlForLog(finalUri))
            Left("empty response body (not an RSS or Atom feed)")
          case DirectOutcome.HttpError(code, finalUri) =>
            log.debug("rssFetch httpError status={} url={}", java.lang.Integer.valueOf(code), urlForLog(finalUri))
            Left(s"HTTP request failed with status $code")
          case DirectOutcome.Failed(msg) => Left(msg)

  def fetchOrDiscover(
      url: String,
      maxFeedBytes: Int = defaultMaxFeedBytes,
      etag: Option[String] = None,
      lastModified: Option[String] = None,
      validateFeed: Array[Byte] => Boolean = FeedDiscovery.looksLikeFeedXml
  ): Either[String, FetchResult] =
    parseInitialUri(normalizeDiscoveryUrl(url)) match
      case Left(msg) => Left(msg)
      case Right(uri) =>
        val deadlineNanos = System.nanoTime() + DiscoveryBudgetNanos
        directFetchFollowingRedirects(
          uri,
          MaxRedirects,
          maxFeedBytes,
          DefaultRequestTimeout,
          etag = etag,
          lastModified = lastModified
        ) match
          case DirectOutcome.NotModified => Right(FetchResult.NotModified)
          case DirectOutcome.Body(bytes, finalUri, et, lm) =>
            Right(FetchResult.Modified(FetchedFeed(bytes, finalUri.toString, et, lm)))
          case DirectOutcome.Html(bytes, finalUri) =>
            val pageTitle = FeedDiscovery.extractPageTitle(bytes)
            val discoveredLinks = FeedDiscovery.discoverFeedUrls(finalUri, bytes)
            tryDiscoveredLinks(finalUri, discoveredLinks, pageTitle, maxFeedBytes, deadlineNanos, validateFeed) match
              case Some(found) => Right(FetchResult.Modified(found))
              case None =>
                val fallback = fallbackDiscoverOnOrigin(
                  finalUri,
                  maxFeedBytes,
                  deadlineNanos,
                  validateFeed,
                  initialPageTitle = pageTitle,
                  alreadyTriedRoot = isOriginRoot(finalUri),
                  alreadyTriedPaths = Set(normalizedPath(finalUri)),
                  reason = "html_no_working_alternate"
                )
                fallback match
                  case Some(found) => Right(FetchResult.Modified(found))
                  case None =>
                    log.debug("rssFetch notRss url={}", urlForLog(finalUri))
                    Left("response appears to be HTML, not an RSS or Atom feed")
          case DirectOutcome.EmptyBody(finalUri) =>
            val fallback =
              if isOriginRoot(finalUri) then None
              else
                fallbackDiscoverOnOrigin(
                  finalUri,
                  maxFeedBytes,
                  deadlineNanos,
                  validateFeed,
                  initialPageTitle = None,
                  alreadyTriedRoot = false,
                  alreadyTriedPaths = Set(normalizedPath(finalUri)),
                  reason = "empty_body"
                )
            fallback match
              case Some(found) => Right(FetchResult.Modified(found))
              case None =>
                log.debug("rssFetch emptyBody url={}", urlForLog(finalUri))
                Left("empty response body (not an RSS or Atom feed)")
          case DirectOutcome.HttpError(code, finalUri) =>
            val fallback =
              if (code == 404 || code == 410) && !isOriginRoot(finalUri) then
                fallbackDiscoverOnOrigin(
                  finalUri,
                  maxFeedBytes,
                  deadlineNanos,
                  validateFeed,
                  initialPageTitle = None,
                  alreadyTriedRoot = false,
                  alreadyTriedPaths = Set(normalizedPath(finalUri)),
                  reason = s"http_$code"
                )
              else None
            fallback match
              case Some(found) => Right(FetchResult.Modified(found))
              case None =>
                log.debug("rssFetch httpError status={} url={}", java.lang.Integer.valueOf(code), urlForLog(finalUri))
                Left(s"HTTP request failed with status $code")
          case DirectOutcome.Failed(msg) => Left(msg)

  private def tryDiscoveredLinks(
      sourceUri: URI,
      links: List[FeedDiscovery.DiscoveredFeed],
      pageTitle: Option[String],
      maxFeedBytes: Int,
      deadlineNanos: Long,
      validateFeed: Array[Byte] => Boolean
  ): Option[FetchedFeed] =
    val it = links.take(MaxDiscoveryCandidates).iterator
    var matched: Option[FetchedFeed] = None
    while it.hasNext && matched.isEmpty && System.nanoTime() < deadlineNanos do
      val d = it.next()
      parseInitialUri(d.url) match
        case Right(nextUri) =>
          val hint = d.title.orElse(pageTitle)
          probeFeedCandidate(nextUri, maxFeedBytes, deadlineNanos, validateFeed, hint).foreach: feed =>
            log.debug("rssFetch discovered feed url={} from html={}", urlForLog(nextUri), urlForLog(sourceUri))
            matched = Some(feed)
        case Left(_) => ()
    matched

  private def fallbackDiscoverOnOrigin(
      initialUri: URI,
      maxFeedBytes: Int,
      deadlineNanos: Long,
      validateFeed: Array[Byte] => Boolean,
      initialPageTitle: Option[String],
      alreadyTriedRoot: Boolean,
      alreadyTriedPaths: Set[String],
      reason: String
  ): Option[FetchedFeed] =
    originRootUri(initialUri).flatMap: rootUri =>
      log.debug(
        "rssFetch discoveryFallback origin={} initialPath={} reason={}",
        urlForLog(rootUri),
        normalizedPath(initialUri),
        reason
      )
      var pageTitleHint = initialPageTitle
      var found: Option[FetchedFeed] = None

      if !alreadyTriedRoot && System.nanoTime() < deadlineNanos then
        val timeout = remainingProbeTimeout(deadlineNanos)
        directFetchFollowingRedirects(rootUri, MaxRedirects, maxFeedBytes, timeout) match
          case DirectOutcome.Body(bytes, finalUri, et, lm) if validateFeed(bytes) =>
            found = Some(FetchedFeed(bytes, finalUri.toString, et, lm, pageTitleHint))
          case DirectOutcome.Html(bytes, finalUri) =>
            val rootTitle = FeedDiscovery.extractPageTitle(bytes)
            pageTitleHint = rootTitle.orElse(pageTitleHint)
            val links = FeedDiscovery.discoverFeedUrls(finalUri, bytes)
            found = tryDiscoveredLinks(finalUri, links, pageTitleHint, maxFeedBytes, deadlineNanos, validateFeed)
          case _ => ()

      if found.isEmpty then
        val it = FeedDiscovery.WellKnownFeedPaths.iterator
        while it.hasNext && found.isEmpty && System.nanoTime() < deadlineNanos do
          val candidatePath = it.next()
          if !alreadyTriedPaths.contains(candidatePath) then
            val candidateUri = rootUri.resolve(candidatePath)
            probeFeedCandidate(candidateUri, maxFeedBytes, deadlineNanos, validateFeed, pageTitleHint).foreach: feed =>
              log.info(
                "rssFetch discoveryMatched origin={} resolvedUrl={} via=well_known_path",
                urlForLog(rootUri),
                feed.resolvedUrl
              )
              found = Some(feed)

      found

  private def probeFeedCandidate(
      uri: URI,
      maxFeedBytes: Int,
      deadlineNanos: Long,
      validateFeed: Array[Byte] => Boolean,
      titleHint: Option[String]
  ): Option[FetchedFeed] =
    if System.nanoTime() >= deadlineNanos then None
    else
      val timeout = remainingProbeTimeout(deadlineNanos)
      directFetchFollowingRedirects(uri, MaxRedirects, maxFeedBytes, timeout) match
        case DirectOutcome.Body(bytes, finalUri, et, lm) if validateFeed(bytes) =>
          Some(FetchedFeed(bytes, finalUri.toString, et, lm, titleHint))
        case _ => None

  private def remainingProbeTimeout(deadlineNanos: Long): Duration =
    val remainingMs = ((deadlineNanos - System.nanoTime()) / 1_000_000L).max(500L)
    Duration.ofMillis(remainingMs.min(ProbeRequestTimeout.toMillis))

  private def originRootUri(uri: URI): Option[URI] =
    val scheme = Option(uri.getScheme).map(_.toLowerCase(Locale.ROOT)).filter(s => s == "http" || s == "https")
    val host = Option(uri.getHost).map(_.trim).filter(_.nonEmpty)
    for
      s <- scheme
      h <- host
      root <- scala.util.Try(new URI(s, null, h, uri.getPort, "/", null, null)).toOption
    yield root

  private def normalizedPath(uri: URI): String =
    val p = Option(uri.getRawPath).getOrElse("")
    if p.isEmpty then "/" else p

  private def isOriginRoot(uri: URI): Boolean =
    val p = normalizedPath(uri)
    p == "/" && uri.getRawQuery == null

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

  private def directFetchFollowingRedirects(
      uri: URI,
      redirectsRemaining: Int,
      maxFeedBytes: Int,
      requestTimeout: Duration,
      etag: Option[String] = None,
      lastModified: Option[String] = None
  ): DirectOutcome =
    val reqBuilder =
      HttpRequest
        .newBuilder(uri)
        .timeout(requestTimeout)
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
        DirectOutcome.NotModified
      else if isRedirect(code) then
        followRedirect(
          resp,
          redirectsRemaining,
          maxFeedBytes,
          requestTimeout,
          etag,
          lastModified
        )
      else if code >= 200 && code < 300 then
        LimitedBodyReader.readAll(resp.body(), maxFeedBytes) match
          case Left(msg) =>
            log.debug("rssFetch tooLarge url={} message={}", urlForLog(uri), msg)
            DirectOutcome.Failed(msg)
          case Right(body) =>
            if isBlankBody(body) then DirectOutcome.EmptyBody(uri)
            else if responseAppearsHtml(resp, body) then DirectOutcome.Html(body, uri)
            else
              log.debug(
                "rssFetch ok status={} bytes={} url={}",
                java.lang.Integer.valueOf(code),
                java.lang.Integer.valueOf(body.length),
                urlForLog(uri)
              )
              val etagOpt = resp.headers().firstValue("ETag").toScala.map(_.trim).filter(_.nonEmpty)
              val lmOpt = resp.headers().firstValue("Last-Modified").toScala.map(_.trim).filter(_.nonEmpty)
              DirectOutcome.Body(body, uri, etagOpt, lmOpt)
      else
        LimitedBodyReader.discard(resp.body())
        DirectOutcome.HttpError(code, uri)
    catch
      case e: Exception =>
        log.warn(
          "rssFetch exception url={} message={}",
          urlForLog(uri),
          Option(e.getMessage).filter(_.nonEmpty).getOrElse(e.getClass.getSimpleName)
        )
        DirectOutcome.Failed(Option(e.getMessage).filter(_.nonEmpty).getOrElse("feed fetch failed"))

  private def isRedirect(code: Int): Boolean =
    code == 301 || code == 302 || code == 303 || code == 307 || code == 308

  private def followRedirect(
      resp: HttpResponse[java.io.InputStream],
      redirectsRemaining: Int,
      maxFeedBytes: Int,
      requestTimeout: Duration,
      etag: Option[String],
      lastModified: Option[String]
  ): DirectOutcome =
    LimitedBodyReader.discard(resp.body())
    if redirectsRemaining <= 0 then DirectOutcome.Failed(s"too many HTTP redirects (limit is $MaxRedirects)")
    else
      val priorUri = resp.uri()
      resp.headers().firstValue("Location").toScala match
        case None =>
          DirectOutcome.Failed(s"HTTP redirect (${resp.statusCode()}) missing Location header")
        case Some(rawLoc) =>
          resolveRedirectTarget(priorUri, rawLoc) match
            case Left(msg) => DirectOutcome.Failed(msg)
            case Right(next) =>
              directFetchFollowingRedirects(
                next,
                redirectsRemaining - 1,
                maxFeedBytes,
                requestTimeout,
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
