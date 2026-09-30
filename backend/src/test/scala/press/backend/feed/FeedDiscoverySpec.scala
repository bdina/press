package press.backend.feed

import java.net.URI
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

@RunWith(classOf[JUnitRunner])
final class FeedDiscoverySpec extends AnyFunSuite, Matchers:

  test("discovers RSS feed from standard link tag"):
    val html =
      """<html>
        |<head>
        |  <title>Blog</title>
        |  <link rel="alternate" type="application/rss+xml" title="RSS Feed" href="https://example.com/rss.xml" />
        |</head>
        |<body>Hello</body>
        |</html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://example.com/blog"), html)
    discovered should have size 1
    discovered.head.url shouldBe "https://example.com/rss.xml"
    discovered.head.title shouldBe Some("RSS Feed")
    discovered.head.mimeType shouldBe "application/rss+xml"

  test("resolves relative and root-relative href against base URI"):
    val html =
      """<html><head>
        |  <link rel="alternate" type="application/rss+xml" href="/feed.xml" />
        |  <link rel="alternate" type="application/atom+xml" href="atom.xml" />
        |</head></html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://example.com/news/article"), html)
    discovered should have size 2
    discovered.map(_.url) shouldBe List("https://example.com/feed.xml", "https://example.com/news/atom.xml")

  test("resolves scheme-relative URL"):
    val html =
      """<html><head>
        |  <link rel="alternate" type="application/rss+xml" href="//cdn.example.com/feed.rss" />
        |</head></html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://example.com/page"), html)
    discovered should have size 1
    discovered.head.url shouldBe "https://cdn.example.com/feed.rss"

  test("discovers feed from NHPR HTML header structure"):
    val html =
      """<!DOCTYPE html>
        |<html lang="en">
        |<head>
        |  <title>Latest from NHPR RSS | New Hampshire Public Radio</title>
        |  <link rel="canonical" href="https://www.nhpr.org/latest-from-nhpr-rss">
        |  <link type="application/rss+xml" rel="alternate" title="Latest from NHPR RSS" href="https://www.nhpr.org/latest-from-nhpr-rss.rss">
        |  <link rel="stylesheet" href="https://use.typekit.net/avf8zpr.css">
        |</head>
        |<body>Content</body>
        |</html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://www.nhpr.org/latest-from-nhpr-rss"), html)
    discovered should have size 1
    discovered.head.url shouldBe "https://www.nhpr.org/latest-from-nhpr-rss.rss"
    discovered.head.title shouldBe Some("Latest from NHPR RSS")

  test("ignores non-alternate links such as stylesheets, canonical, and icons"):
    val html =
      """<html><head>
        |  <link rel="stylesheet" href="/style.css">
        |  <link rel="canonical" href="https://example.com/page">
        |  <link rel="icon" type="image/png" href="/favicon.png">
        |</head></html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://example.com/page"), html)
    discovered shouldBe empty

  test("prioritizes RSS and Atom before other XML types"):
    val html =
      """<html><head>
        |  <link rel="alternate" type="text/xml" href="https://example.com/generic.xml" />
        |  <link rel="alternate" type="application/atom+xml" href="https://example.com/atom.xml" />
        |  <link rel="alternate" type="application/rss+xml" href="https://example.com/rss.xml" />
        |</head></html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://example.com/"), html)
    discovered.map(_.url) shouldBe List(
      "https://example.com/rss.xml",
      "https://example.com/atom.xml",
      "https://example.com/generic.xml"
    )

  test("rejects unsupported URL schemes like javascript or ftp"):
    val html =
      """<html><head>
        |  <link rel="alternate" type="application/rss+xml" href="ftp://example.com/rss.xml" />
        |  <link rel="alternate" type="application/rss+xml" href="javascript:alert(1)" />
        |</head></html>""".stripMargin
    val discovered = FeedDiscovery.discoverFeedUrls(URI.create("https://example.com/"), html)
    discovered shouldBe empty
