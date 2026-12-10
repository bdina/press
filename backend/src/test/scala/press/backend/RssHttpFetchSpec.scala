package press.backend

import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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

  private def dispatcher(routes: PartialFunction[String, MockResponse]): Dispatcher =
    new Dispatcher:
      override def dispatch(request: RecordedRequest): MockResponse =
        val path = Option(request.getPath).getOrElse("/")
        routes.applyOrElse(path, (_: String) => MockResponse().setResponseCode(404))

  test("fetch rejects whitespace-only HTTP 200 response body"):
    val server = MockWebServer()
    server.setDispatcher(dispatcher {
      case "/rss.aspx" => MockResponse().setResponseCode(200).setBody("  \r\n\t ")
    })
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
    try
      RssHttpFetch.fetchOrDiscover(server.url("/rss.aspx").toString) shouldBe Left(
        "empty response body (not an RSS or Atom feed)"
      )
    finally server.shutdown()

  test("normalizeDiscoveryUrl defaults scheme-less hosts to https while keeping explicit schemes"):
    RssHttpFetch.normalizeDiscoveryUrl("unhwildcats.com") shouldBe "https://unhwildcats.com"
    RssHttpFetch.normalizeDiscoveryUrl("unhwildcats.com/rss") shouldBe "https://unhwildcats.com/rss"
    RssHttpFetch.normalizeDiscoveryUrl("//example.com/feed") shouldBe "https://example.com/feed"
    RssHttpFetch.normalizeDiscoveryUrl("http://example.com/feed") shouldBe "http://example.com/feed"
    RssHttpFetch.normalizeDiscoveryUrl("ftp://example.com/feed") shouldBe "ftp://example.com/feed"
    RssHttpFetch.fetchOrDiscover("ftp://example.com/feed") shouldBe Left(
      "unsupported URL scheme: 'ftp'; only http and https are allowed"
    )

  test("fetchOrDiscover falls back from empty legacy /rss.aspx to /rss redirect and captures homepage title"):
    val server = MockWebServer()
    val feedXml = rssFixture
    server.setDispatcher(dispatcher {
      case "/rss.aspx" =>
        MockResponse().setResponseCode(200).setBody("")
      case "/" =>
        MockResponse()
          .setResponseCode(200)
          .addHeader("Content-Type", "text/html; charset=utf-8")
          .setBody("<!DOCTYPE html><html><head><title>UNH Athletics</title></head><body>Home</body></html>")
      case "/rss" =>
        MockResponse().setResponseCode(302).addHeader("Location", "/api/v2/rss/xml")
      case "/api/v2/rss/xml" =>
        MockResponse()
          .setResponseCode(200)
          .addHeader("Content-Type", "application/xml; charset=utf-8")
          .setBody(feedXml)
    })
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
    try
      RssHttpFetch.fetchOrDiscover(server.url("/rss.aspx").toString) match
        case Right(RssHttpFetch.FetchResult.Modified(feed)) =>
          feed.resolvedUrl shouldBe server.url("/api/v2/rss/xml").toString
          feed.titleHint shouldBe Some("UNH Athletics")
          feed.bytes.length should be > 0
        case other => fail(s"expected discovered feed, got $other")
      // Background refresh fetch() remains strict and does not run fallback probes
      RssHttpFetch.fetch(server.url("/rss.aspx").toString) shouldBe Left(
        "empty response body (not an RSS or Atom feed)"
      )
    finally server.shutdown()

  test("fetchOrDiscover falls back to well-known /feed path when HTML homepage lacks alternate link"):
    val server = MockWebServer()
    val feedXml = rssFixture
    server.setDispatcher(dispatcher {
      case "/" =>
        MockResponse()
          .setResponseCode(200)
          .addHeader("Content-Type", "text/html; charset=utf-8")
          .setBody("<html><head><title>Site Without Link Tag</title></head><body>Hi</body></html>")
      case "/feed" =>
        MockResponse()
          .setResponseCode(200)
          .addHeader("Content-Type", "application/rss+xml; charset=utf-8")
          .setBody(feedXml)
    })
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
    try
      RssHttpFetch.fetchOrDiscover(server.url("/").toString) match
        case Right(RssHttpFetch.FetchResult.Modified(feed)) =>
          feed.resolvedUrl shouldBe server.url("/feed").toString
          feed.titleHint shouldBe Some("Site Without Link Tag")
        case other => fail(s"expected fallback discovery to /feed, got $other")
    finally server.shutdown()

  test("fetchOrDiscover tries subsequent alternate link when first discovered link fails"):
    val server = MockWebServer()
    val feedXml = rssFixture
    server.setDispatcher(dispatcher {
      case "/blog" =>
        MockResponse()
          .setResponseCode(200)
          .addHeader("Content-Type", "text/html; charset=utf-8")
          .setBody(
            """<html><head>
              |<title>My Blog</title>
              |<link rel="alternate" type="application/rss+xml" title="Broken RSS" href="/broken.xml" />
              |<link rel="alternate" type="application/atom+xml" title="Working Atom" href="/atom.xml" />
              |</head></html>""".stripMargin
          )
      case "/broken.xml" =>
        MockResponse().setResponseCode(404)
      case "/atom.xml" =>
        MockResponse()
          .setResponseCode(200)
          .addHeader("Content-Type", "application/atom+xml; charset=utf-8")
          .setBody(feedXml)
    })
    server.start(java.net.InetAddress.getLoopbackAddress, 0)
    try
      RssHttpFetch.fetchOrDiscover(server.url("/blog").toString) match
        case Right(RssHttpFetch.FetchResult.Modified(feed)) =>
          feed.resolvedUrl shouldBe server.url("/atom.xml").toString
          feed.titleHint shouldBe Some("Working Atom")
        case other => fail(s"expected fallback to second alternate link, got $other")
    finally server.shutdown()
