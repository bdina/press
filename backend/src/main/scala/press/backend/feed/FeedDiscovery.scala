package press.backend.feed

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import scala.util.matching.Regex

object FeedDiscovery:
  private val LinkTagPattern: Regex = """(?is)<link\b([^>]+)>""".r
  private val AttrPattern: Regex = """(?is)\b([a-zA-Z0-9_\-:]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""".r
  private val TitleTagPattern: Regex = """(?is)<title\b[^>]*>(.*?)</title>""".r
  private val NumericEntityPattern: Regex = """&#(?:x([0-9a-fA-F]+)|(\d+));""".r
  private val MaxPageTitleLength = 200

  val WellKnownFeedPaths: List[String] =
    List("/feed", "/rss", "/rss.xml", "/atom.xml", "/feed.xml", "/index.xml")

  final case class DiscoveredFeed(url: String, title: Option[String], mimeType: String)

  def extractPageTitle(htmlBytes: Array[Byte]): Option[String] =
    extractPageTitle(String(htmlBytes, StandardCharsets.UTF_8))

  def extractPageTitle(html: String): Option[String] =
    TitleTagPattern.findFirstMatchIn(html).flatMap: m =>
      val decoded = decodeHtmlEntities(m.group(1))
      val collapsed = decoded.replaceAll("""\s+""", " ").trim
      if collapsed.isEmpty then None
      else if collapsed.length <= MaxPageTitleLength then Some(collapsed)
      else Some(collapsed.take(MaxPageTitleLength).trim)

  def looksLikeFeedXml(bytes: Array[Byte]): Boolean =
    if bytes.isEmpty then false
    else
      val n = bytes.length.min(2048)
      val raw = String(bytes, 0, n, StandardCharsets.UTF_8)
      val stripped = raw.stripPrefix("\uFEFF").trim.toLowerCase(Locale.ROOT)
      if stripped.isEmpty || stripped.startsWith("<!doctype html") || stripped.startsWith("<html") then false
      else
        stripped.contains("<rss") ||
        stripped.contains("<feed") ||
        stripped.contains("<rdf:rdf")

  private def decodeHtmlEntities(raw: String): String =
    val numericDecoded = NumericEntityPattern.replaceAllIn(
      raw,
      m =>
        val codeOpt =
          Option(m.group(1)).flatMap(h => scala.util.Try(Integer.parseInt(h, 16)).toOption)
            .orElse(Option(m.group(2)).flatMap(d => scala.util.Try(Integer.parseInt(d, 10)).toOption))
        codeOpt.filter(cp => cp >= 0x20 && cp <= 0x10ffff && Character.isValidCodePoint(cp)) match
          case Some(cp) => Regex.quoteReplacement(new String(Character.toChars(cp)))
          case None => Regex.quoteReplacement(m.matched)
    )
    numericDecoded
      .replace("&amp;", "&")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&quot;", "\"")
      .replace("&apos;", "'")
      .replace("&nbsp;", " ")

  def discoverFeedUrls(baseUri: URI, htmlBytes: Array[Byte]): List[DiscoveredFeed] =
    val html = String(htmlBytes, StandardCharsets.UTF_8)
    discoverFeedUrls(baseUri, html)

  def discoverFeedUrls(baseUri: URI, html: String): List[DiscoveredFeed] =
    val candidates = LinkTagPattern.findAllMatchIn(html).flatMap { m =>
      val tagContent = m.group(1)
      val attrs = parseAttributes(tagContent)
      for
        href <- attrs.get("href").map(_.trim).filter(_.nonEmpty)
        relStr <- attrs.get("rel")
        relTokens = relStr.toLowerCase(Locale.ROOT).split("""\s+""").toSet
        if relTokens.contains("alternate")
        ctype = attrs.getOrElse("type", "").toLowerCase(Locale.ROOT).trim
        if isFeedContentType(ctype)
        resolvedUrl <- resolveUrl(baseUri, href)
      yield
        val title = attrs.get("title").map(decodeHtmlEntities).map(_.replaceAll("""\s+""", " ").trim).filter(_.nonEmpty)
        DiscoveredFeed(resolvedUrl, title, ctype)
    }.toList

    candidates.sortWith { (a, b) =>
      priorityOf(a.mimeType) < priorityOf(b.mimeType)
    }

  private def priorityOf(mimeType: String): Int =
    if mimeType.contains("application/rss+xml") then 1
    else if mimeType.contains("application/atom+xml") then 2
    else if mimeType.contains("application/json") then 3
    else 4

  private def isFeedContentType(ctype: String): Boolean =
    ctype.contains("application/rss+xml") ||
      ctype.contains("application/atom+xml") ||
      ctype.contains("application/json") ||
      ctype.contains("text/xml") ||
      ctype.contains("application/xml")

  private def resolveUrl(baseUri: URI, href: String): Option[String] =
    try
      val resolved = baseUri.resolve(href.trim)
      val scheme = Option(resolved.getScheme).map(_.toLowerCase(Locale.ROOT)).getOrElse("")
      if scheme == "http" || scheme == "https" then Some(resolved.toString)
      else None
    catch
      case _: Exception => None

  private def parseAttributes(tag: String): Map[String, String] =
    val map = collection.mutable.Map.empty[String, String]
    AttrPattern.findAllMatchIn(tag).foreach { m =>
      val name = m.group(1).toLowerCase(Locale.ROOT)
      val value = Option(m.group(2)).orElse(Option(m.group(3))).orElse(Option(m.group(4))).getOrElse("")
      map.put(name, value)
    }
    map.toMap
