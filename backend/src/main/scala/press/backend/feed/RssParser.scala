package press.backend.feed

import com.rometools.rome.feed.synd.SyndEntry
import com.rometools.rome.feed.synd.SyndContent
import com.rometools.rome.io.SyndFeedInput
import com.rometools.rome.io.XmlReader
import press.backend.repository.jdbc.JdbcFeedEntryRepository.FeedItemUpsert

import java.io.ByteArrayInputStream
import java.nio.charset.StandardCharsets
import java.time.Instant
import scala.jdk.CollectionConverters.*

object RssParser:
  private val MediaRssNsAttr = """ xmlns:media="http://search.yahoo.com/mrss/""""

  private def patchUnboundMediaPrefix(bytes: Array[Byte]): Array[Byte] =
    val text = String(bytes, StandardCharsets.UTF_8)
    if !text.contains("media:") || text.contains("xmlns:media") then bytes
    else
      val replaced = text.replaceFirst("(?i)<rss(\\s[^>]*)?>", "<rss" + MediaRssNsAttr + "$1>")
      if replaced eq text then bytes
      else replaced.getBytes(StandardCharsets.UTF_8)

  def parse(
      bytes: Array[Byte],
      fetchedAt: Instant
  ): Either[String, (Option[String], Option[String], List[FeedItemUpsert])] =
    try
      val input = SyndFeedInput()
      val normalized = patchUnboundMediaPrefix(bytes)
      val feed = input.build(XmlReader(ByteArrayInputStream(normalized)))
      val title = Option(feed.getTitle).map(_.trim).filter(_.nonEmpty)
      val link = Option(feed.getLink).map(_.trim).filter(_.nonEmpty)
      val items = feed.getEntries.asScala.toList.map(entryToUpsert(_, fetchedAt))
      Right((title, link, items))
    catch
      case e: Exception => Left(Option(e.getMessage).filter(_.nonEmpty).getOrElse("parse failed"))

  private def entryToUpsert(e: SyndEntry, fetchedAt: Instant): FeedItemUpsert =
    val guid = stableGuid(e)
    val url = Option(e.getLink).map(_.trim).filter(_.nonEmpty)
    val author = Option(e.getAuthor).map(_.trim).filter(_.nonEmpty)
    val published =
      Option(e.getPublishedDate).map(d => Instant.ofEpochMilli(d.getTime)).orElse(Some(fetchedAt))
    val etitle = Option(e.getTitle).map(_.trim).filter(_.nonEmpty)
    val selected = preferredContentAndMime(e).orElse(descriptionContentAndMime(e))
    FeedItemUpsert(
      guid,
      url,
      author,
      published,
      etitle,
      selected.map(_._1),
      selected.map(_._2)
    )

  private def preferredContentAndMime(e: SyndEntry): Option[(String, String)] =
    e.getContents.asScala.toList
      .collectFirst(Function.unlift(contentValueAndMime))

  private def descriptionContentAndMime(e: SyndEntry): Option[(String, String)] =
    Option(e.getDescription)
      .flatMap(contentValueAndMime)
      .map: pair =>
        (pair._1, "text/html")

  private def contentValueAndMime(c: SyndContent): Option[(String, String)] =
    Option(c.getValue)
      .map(_.trim)
      .filter(_.nonEmpty)
      .map: value =>
        val ctype = Option(c.getType).map(_.trim).filter(_.nonEmpty).getOrElse("text/html")
        (value, ctype)

  private def stableGuid(e: SyndEntry): String =
    Option(e.getUri).map(_.trim).filter(_.nonEmpty)
      .orElse(Option(e.getLink).map(_.trim).filter(_.nonEmpty))
      .getOrElse:
        val t = Option(e.getTitle).getOrElse("")
        val l = Option(e.getLink).getOrElse("")
        val p = Option(e.getPublishedDate).map(_.getTime).getOrElse(0L)
        s"gen-${(t + l + p).hashCode.toLong}"
