package press.backend.feed

import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.Locale
import scala.util.matching.Regex

object FeedDiscovery:
  private val LinkTagPattern: Regex = """(?is)<link\b([^>]+)>""".r
  private val AttrPattern: Regex = """(?is)\b([a-zA-Z0-9_\-:]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))""".r

  final case class DiscoveredFeed(url: String, title: Option[String], mimeType: String)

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
        val title = attrs.get("title").map(_.trim).filter(_.nonEmpty)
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
