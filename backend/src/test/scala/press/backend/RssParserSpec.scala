package press.backend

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
    val r = RssParser.parse(xml.getBytes(java.nio.charset.StandardCharsets.UTF_8))
    r match
      case Left(msg) => fail(s"parse failed: $msg")
      case Right((title, link, items)) =>
        (title, link, items.size, items.headOption.exists(_.guid.nonEmpty)) shouldBe
          (Some("Reason.com"), Some("https://reason.com/"), 1, true)
