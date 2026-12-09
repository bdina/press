package press.backend

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.feed.RssHttpFetch

import scala.io.Source

@RunWith(classOf[JUnitRunner])
final class RssHttpFetchSpec extends AnyFunSuite, Matchers:

  private def rssFixture: String =
    val stream = getClass.getResourceAsStream("/feed/rss.xml")
    try Source.fromInputStream(stream, "UTF-8").mkString
    finally stream.close()

  test("fetch follows redirects up to limit and returns body"):
    val server = MockWebServer()
    server.start()
    try
      val location = server.url("/b.xml").toString
      server.enqueue(
        MockResponse()
          .setResponseCode(302)
          .addHeader("Location", location)
      )
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val u = server.url("/a.xml").toString
      RssHttpFetch.fetch(u) match
        case Right(RssHttpFetch.FetchResult.Modified(feed)) => feed.bytes.length should be > 0
        case Right(RssHttpFetch.FetchResult.NotModified) => fail("unexpected 304")
        case Left(msg) => fail(msg)
    finally server.shutdown()

  test("fetch rejects excessive redirects"):
    val server = MockWebServer()
    server.start()
    try
      val next = server.url("/next").toString
      (0 until 8).foreach: _ =>
        server.enqueue(
          MockResponse()
            .setResponseCode(302)
            .addHeader("Location", next)
        )
      RssHttpFetch.fetch(server.url("/start").toString) shouldBe Left(
        s"too many HTTP redirects (limit is ${RssHttpFetch.MaxRedirects})"
      )
    finally server.shutdown()

  test("fetch rejects redirect to unsupported scheme in Location"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setResponseCode(302)
        .addHeader("Location", "ftp://example.com/x")
    )
    server.start()
    try
      RssHttpFetch.fetch(server.url("/a").toString) shouldBe Left(
        "bad redirect target: unsupported URL scheme: 'ftp'; only http and https are allowed"
      )
    finally server.shutdown()

  test("fetch reports non-success status"):
    val server = MockWebServer()
    server.enqueue(MockResponse().setResponseCode(404))
    server.start()
    try
      RssHttpFetch.fetch(server.url("/missing").toString) shouldBe Left("HTTP request failed with status 404")
    finally server.shutdown()

  test("fetch rejects obvious HTML by content type"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody("<html><body>x</body></html>")
        .addHeader("Content-Type", "text/html; charset=utf-8")
    )
    server.start()
    try
      RssHttpFetch.fetch(server.url("/page").toString) shouldBe Left(
        "response appears to be HTML, not an RSS or Atom feed"
      )
    finally server.shutdown()

  test("fetch rejects HTML-like body when type is ambiguous"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setBody("<!DOCTYPE html><html></html>")
        .addHeader("Content-Type", "application/octet-stream")
    )
    server.start()
    try
      RssHttpFetch.fetch(server.url("/blob").toString) shouldBe Left(
        "response appears to be HTML, not an RSS or Atom feed"
      )
    finally server.shutdown()

  test("initial URL with unsupported scheme"):
    RssHttpFetch.fetch("ftp://example.com/feed") shouldBe Left(
      "unsupported URL scheme: 'ftp'; only http and https are allowed"
    )

  test("fetch rejects body larger than maxFeedBytes"):
    val server = MockWebServer()
    val buf = Buffer()
    buf.write(Array.fill[Byte](5000)(0x20))
    server.enqueue(
      MockResponse()
        .setBody(buf)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
    )
    server.start()
    try
      RssHttpFetch.fetch(server.url("/big.xml").toString, maxFeedBytes = 100) shouldBe Left(
        "response too large (max 100 bytes)"
      )
    finally server.shutdown()

  test("fetchOrDiscover discovers feed from HTML with alternate link"):
    val server = MockWebServer()
    val feedXml = rssFixture
    server.start()
    try
      val feedUrl = server.url("/feed.xml").toString
      val html = s"""<html><head><link rel="alternate" type="application/rss+xml" href="$feedUrl" /></head></html>"""
      server.enqueue(
        MockResponse()
          .setBody(html)
          .addHeader("Content-Type", "text/html; charset=utf-8")
      )
      server.enqueue(
        MockResponse()
          .setBody(feedXml)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val pageUrl = server.url("/page").toString
      RssHttpFetch.fetchOrDiscover(pageUrl) match
        case Left(msg) => fail(s"fetchOrDiscover failed: $msg")
        case Right(RssHttpFetch.FetchResult.NotModified) => fail("unexpected 304")
        case Right(RssHttpFetch.FetchResult.Modified(fetched)) =>
          fetched.resolvedUrl shouldBe feedUrl
          fetched.bytes.length should be > 0
    finally server.shutdown()

  test("fetchOrDiscover resolves relative feed URL in HTML"):
    val server = MockWebServer()
    server.start()
    try
      val html = """<html><head><link rel="alternate" type="application/rss+xml" href="/rss.xml" /></head></html>"""
      server.enqueue(
        MockResponse()
          .setBody(html)
          .addHeader("Content-Type", "text/html; charset=utf-8")
      )
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
      )
      val pageUrl = server.url("/article/1").toString
      val expectedFeedUrl = server.url("/rss.xml").toString
      RssHttpFetch.fetchOrDiscover(pageUrl) match
        case Left(msg) => fail(s"fetchOrDiscover failed: $msg")
        case Right(RssHttpFetch.FetchResult.NotModified) => fail("unexpected 304")
        case Right(RssHttpFetch.FetchResult.Modified(fetched)) =>
          fetched.resolvedUrl shouldBe expectedFeedUrl
          fetched.bytes.length should be > 0
    finally server.shutdown()

  test("fetchOrDiscover discovers feed from NHPR-style HTML"):
    val server = MockWebServer()
    server.start()
    try
      val feedUrl = server.url("/latest-from-nhpr-rss.rss").toString
      val html =
        s"""<!DOCTYPE html>
           |<html lang="en">
           |<head>
           |  <title>Latest from NHPR RSS | New Hampshire Public Radio</title>
           |  <link type="application/rss+xml" rel="alternate" title="Latest from NHPR RSS" href="$feedUrl">
           |</head>
           |<body>NHPR Content</body>
           |</html>""".stripMargin
      server.enqueue(
        MockResponse()
          .setBody(html)
          .addHeader("Content-Type", "text/html; charset=utf-8")
      )
      server.enqueue(
        MockResponse()
          .setBody(rssFixture)
          .addHeader("Content-Type", "application/xml; charset=utf-8")
      )
      val pageUrl = server.url("/latest-from-nhpr-rss").toString
      RssHttpFetch.fetchOrDiscover(pageUrl) match
        case Left(msg) => fail(s"fetchOrDiscover failed: $msg")
        case Right(RssHttpFetch.FetchResult.NotModified) => fail("unexpected 304")
        case Right(RssHttpFetch.FetchResult.Modified(fetched)) =>
          fetched.resolvedUrl shouldBe feedUrl
          fetched.bytes.length should be > 0
    finally server.shutdown()

  test("fetch sends conditional headers when etag and lastModified are provided"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setResponseCode(200)
        .setBody(rssFixture)
        .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
        .addHeader("ETag", "\"tag123\"")
        .addHeader("Last-Modified", "Sun, 04 Oct 2026 12:00:00 GMT")
    )
    server.start()
    try
      val u = server.url("/feed.xml").toString
      RssHttpFetch.fetch(u, etag = Some("\"prev-tag\""), lastModified = Some("Sat, 03 Oct 2026 12:00:00 GMT")) match
        case Left(msg) => fail(msg)
        case Right(RssHttpFetch.FetchResult.NotModified) => fail("unexpected 304")
        case Right(RssHttpFetch.FetchResult.Modified(feed)) =>
          feed.etag shouldBe Some("\"tag123\"")
          feed.lastModified shouldBe Some("Sun, 04 Oct 2026 12:00:00 GMT")
      val req = server.takeRequest()
      req.getHeader("If-None-Match") shouldBe "\"prev-tag\""
      req.getHeader("If-Modified-Since") shouldBe "Sat, 03 Oct 2026 12:00:00 GMT"
    finally server.shutdown()

  test("fetch returns NotModified on HTTP 304 response"):
    val server = MockWebServer()
    server.enqueue(
      MockResponse()
        .setResponseCode(304)
    )
    server.start()
    try
      val u = server.url("/feed.xml").toString
      RssHttpFetch.fetch(u, etag = Some("\"cached\"")) match
        case Right(RssHttpFetch.FetchResult.NotModified) => ()
        case Right(RssHttpFetch.FetchResult.Modified(_)) => fail("expected NotModified")
        case Left(msg) => fail(msg)
      val req = server.takeRequest()
      req.getHeader("If-None-Match") shouldBe "\"cached\""
    finally server.shutdown()

  test("fetch rejects empty HTTP 200 response body"):
    val server = MockWebServer()
    server.enqueue(MockResponse().setResponseCode(200).setBody(""))
    server.start()
    try
      RssHttpFetch.fetch(server.url("/rss.aspx").toString) shouldBe Left(
        "empty response body (not an RSS or Atom feed)"
      )
    finally server.shutdown()

  test("fetch rejects whitespace-only HTTP 200 response body"):
    val server = MockWebServer()
    server.enqueue(MockResponse().setResponseCode(200).setBody("  \r\n\t "))
    server.start()
    try
      RssHttpFetch.fetchOrDiscover(server.url("/rss.aspx").toString) shouldBe Left(
        "empty response body (not an RSS or Atom feed)"
      )
    finally server.shutdown()
