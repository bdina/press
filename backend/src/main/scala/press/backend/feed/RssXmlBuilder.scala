package press.backend.feed

import press.backend.api.dto.Entry

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import scala.xml.Utility.escape

object RssXmlBuilder:
  private val Rfc1123 =
    DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss O", Locale.US).withZone(ZoneOffset.UTC)

  def build(channelTitle: String, channelLink: Option[String], entries: Seq[Entry]): String =
    val link = channelLink.filter(_.nonEmpty).getOrElse("https://localhost/")
    val items = entries.map(itemXml).mkString("\n")
    s"""<?xml version="1.0" encoding="UTF-8"?>
       |<rss version="2.0">
       |  <channel>
       |    <title>${escape(channelTitle)}</title>
       |    <link>${escape(link)}</link>
       |    <description>${escape(channelTitle)}</description>
       |$items
       |  </channel>
       |</rss>
       |""".stripMargin

  private def itemXml(e: Entry): String =
    val title = escape(e.title.getOrElse(""))
    val url = escape(e.url.getOrElse(""))
    val pub =
      e.published
        .map(ms => Rfc1123.format(Instant.ofEpochMilli(ms)))
        .map(escape)
        .getOrElse("")
    val descRaw = e.content.getOrElse("").replace("]]>", "]]]]><![CDATA[>")
    s"""    <item>
       |      <title>$title</title>
       |      <link>$url</link>
       |      <pubDate>$pub</pubDate>
       |      <description><![CDATA[$descRaw]]></description>
       |    </item>""".stripMargin
