package press.backend

import java.nio.charset.StandardCharsets
import java.time.Instant
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.feed.RssParser

@RunWith(classOf[JUnitRunner])
final class RssParserSpec extends AnyFunSuite, Matchers:

  test("parse RSS with media: elements but no xmlns:media (Reason.com-style)"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><rss version="0.92">
        |<channel>
        |<title>Reason.com</title>
        |<link>https://reason.com/</link>
        |<item>
        |<title>Test</title>
        |<link>https://reason.com/t/</link>
        |<media:thumbnail url="https://example.com/x.jpg" width="1" height="1" />
        |</item>
        |</channel>
        |</rss>""".stripMargin
    val r = RssParser.parse(xml.getBytes(StandardCharsets.UTF_8))
    r match
      case Left(msg) => fail(s"parse failed: $msg")
      case Right((title, link, items)) =>
        (title, link, items.size, items.headOption.exists(_.guid.nonEmpty)) shouldBe
          (Some("Reason.com"), Some("https://reason.com/"), 1, true)
        items.head.published shouldBe None

  test("keeps published empty when item has no publish or update date"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0">
        |<channel><title>T</title><link>https://x/</link>
        |<item><title>A</title><link>https://x/a</link></item>
        |</channel></rss>""".stripMargin
    RssParser.parse(xml.getBytes(StandardCharsets.UTF_8)) match
      case Left(msg) => fail(msg)
      case Right((_, _, items)) =>
        items should have size 1
        items.head.published shouldBe None

  test("uses feed pubDate when present"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0">
        |<channel><title>T</title><link>https://x/</link>
        |<item>
        |<title>A</title>
        |<link>https://x/a</link>
        |<pubDate>Wed, 01 Jan 2024 12:00:00 GMT</pubDate>
        |</item>
        |</channel></rss>""".stripMargin
    val expected = Instant.parse("2024-01-01T12:00:00Z")
    RssParser.parse(xml.getBytes(StandardCharsets.UTF_8)) match
      case Left(msg) => fail(msg)
      case Right((_, _, items)) =>
        items should have size 1
        items.head.published shouldBe Some(expected)

  test("uses updated date when published date is absent"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><feed xmlns="http://www.w3.org/2005/Atom">
        |<title>T</title>
        |<entry>
        |<title>A</title>
        |<id>tag:x,2024:a</id>
        |<updated>2024-01-02T03:04:05Z</updated>
        |<link href="https://x/a"/>
        |</entry>
        |</feed>""".stripMargin
    val expected = Instant.parse("2024-01-02T03:04:05Z")
    RssParser.parse(xml.getBytes(StandardCharsets.UTF_8)) match
      case Left(msg) => fail(msg)
      case Right((_, _, items)) =>
        items should have size 1
        items.head.published shouldBe Some(expected)

  test("prefers content:encoded over description when both are present"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"
        |xmlns:content="http://purl.org/rss/1.0/modules/content/">
        |<channel><title>T</title><link>https://x/</link>
        |<item>
        |<title>A</title>
        |<link>https://x/a</link>
        |<description><![CDATA[teaser paragraph]]></description>
        |<content:encoded><![CDATA[<p>full body</p><img src="https://x/img.jpg" />]]></content:encoded>
        |</item>
        |</channel></rss>""".stripMargin
    RssParser.parse(xml.getBytes(StandardCharsets.UTF_8)) match
      case Left(msg) => fail(msg)
      case Right((_, _, items)) =>
        items should have size 1
        val one = items.head
        one.content shouldBe Some("""<p>full body</p><img src="https://x/img.jpg" />""")
        one.contentMime shouldBe Some("html")

  test("falls back to description when no module content is present"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0">
        |<channel><title>T</title><link>https://x/</link>
        |<item>
        |<title>A</title>
        |<link>https://x/a</link>
        |<description><![CDATA[only teaser]]></description>
        |</item>
        |</channel></rss>""".stripMargin
    RssParser.parse(xml.getBytes(StandardCharsets.UTF_8)) match
      case Left(msg) => fail(msg)
      case Right((_, _, items)) =>
        items should have size 1
        val one = items.head
        one.content shouldBe Some("only teaser")
        one.contentMime shouldBe Some("text/html")

  test("keeps module content mime type as parsed by Rome"):
    val xml =
      """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"
        |xmlns:content="http://purl.org/rss/1.0/modules/content/">
        |<channel><title>T</title><link>https://x/</link>
        |<item>
        |<title>A</title>
        |<link>https://x/a</link>
        |<content:encoded type="text/plain"><![CDATA[plain text body]]></content:encoded>
        |</item>
        |</channel></rss>""".stripMargin
    RssParser.parse(xml.getBytes(StandardCharsets.UTF_8)) match
      case Left(msg) => fail(msg)
      case Right((_, _, items)) =>
        items should have size 1
        val one = items.head
        one.content shouldBe Some("plain text body")
        one.contentMime shouldBe Some("html")
