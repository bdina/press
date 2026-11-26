package press.backend

import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.net.ServerSocket
import scala.util.control.NonFatal

object NativeAgentExercise:
  private val port = pickFreePort()
  private val baseUrl = s"http://127.0.0.1:${port}"
  private val client = HttpClient.newBuilder().build()

  def main(args: Array[String]): Unit =
    System.setProperty("press.http.host", "0.0.0.0")
    System.setProperty("press.http.port", port.toString)
    System.setProperty("press.jdbc.url", "jdbc:h2:./backend/build/native-agent/db/press")
    System.setProperty("press.jdbc.user", "sa")
    System.setProperty("press.jdbc.password", "")
    System.setProperty("press.refresh.enabled", "false")
    val serverThread = Thread(() => Main.main(Array.empty), "native-agent-main")
    serverThread.setDaemon(true)
    serverThread.start()
    waitUntilReady()
    if !Main.checkHealth("127.0.0.1", port) then
      throw RuntimeException("Main.checkHealth failed in NativeAgentExercise")
    val _ = get("/")
    val _ = get("/assets/press-frontend.js")
    val _ = get("/favicon.ico")
    val (setupStatus, setupBody) =
      postJsonAllowError(
        "/rest/user/initialSetup",
        """{"name":"admin","password":"secret12","email":"agent@press.local"}""",
        Map.empty
      )
    if setupStatus >= 400 && !setupBody.contains("SETUP_DONE") then
      throw RuntimeException(s"initial setup failed status=$setupStatus body=$setupBody")
    val _ = get("/rest/user/settings", Map("Authorization" -> basicAuth("admin", "secret12")))
    val _ = get("/rest/category/get", Map("Authorization" -> basicAuth("admin", "secret12")))
    val _ = get("/rest/entry/tags", Map("Authorization" -> basicAuth("admin", "secret12")))
    val _ = get("/rest/admin/metrics", Map("Authorization" -> basicAuth("admin", "secret12")))
    val _ = get("/rest/admin/metrics?format=logfmt", Map("Authorization" -> basicAuth("admin", "secret12")))
    val profile = postJson(
      "/rest/user/profile",
      """{"currentPassword":"secret12","generateReaderApiPassword":true}""",
      Map("Authorization" -> basicAuth("admin", "secret12"))
    )
    val readerApiPassword = jsonField(profile, "readerApiPassword")
    if readerApiPassword.isEmpty then throw RuntimeException("missing readerApiPassword from profile response")
    val clientLogin = get(
      s"/api/greader.php/accounts/ClientLogin?Email=admin&Passwd=${urlEnc(readerApiPassword)}",
      Map.empty
    )
    val auth = clientLogin.linesIterator.find(_.startsWith("Auth=")).map(_.stripPrefix("Auth=").trim).getOrElse("")
    if auth.isEmpty then throw RuntimeException("missing Auth from ClientLogin")
    val authHeader = Map("Authorization" -> s"GoogleLogin auth=$auth")
    val _ = get("/api/greader.php/reader/api/0/subscription/list?output=json", authHeader)
    val _ = get("/api/greader.php/reader/api/0/tag/list?output=json", authHeader)
    val _ = get("/api/greader.php/reader/api/0/unread-count?output=json", authHeader)
    val token = get("/api/greader.php/reader/api/0/token", authHeader).trim
    val formBody =
      s"T=${urlEnc(token)}&output=json&i=${urlEnc("tag:google.com,2005:reader/item/deadbeef")}"
    val _ = postForm("/api/greader.php/reader/api/0/stream/items/contents", formBody, authHeader)
    exercisePressRoutes()
    exerciseRome()
    System.exit(0)

  private def exerciseRome(): Unit =
    val rss2Xml =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<rss version="2.0" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:content="http://purl.org/rss/1.0/modules/content/">
        |<channel>
        |  <title>Sample Feed</title>
        |  <link>https://example.com/</link>
        |  <description>Sample RSS 2.0</description>
        |  <item>
        |    <title>Sample Entry</title>
        |    <link>https://example.com/entry/1</link>
        |    <description>Entry description</description>
        |    <content:encoded><![CDATA[<p>Full content</p>]]></content:encoded>
        |    <category>Category1</category>
        |    <category domain="https://example.com/tags">Category2</category>
        |    <dc:creator>Author Name</dc:creator>
        |    <dc:date>2024-01-01T12:00:00Z</dc:date>
        |    <enclosure url="https://example.com/audio.mp3" length="12345" type="audio/mpeg"/>
        |    <guid isPermaLink="false">guid-1234</guid>
        |    <pubDate>Mon, 01 Jan 2024 12:00:00 GMT</pubDate>
        |  </item>
        |</channel>
        |</rss>""".stripMargin

    val rss092Xml =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<rss version="0.92">
        |<channel>
        |  <title>Reason 092</title>
        |  <link>https://reason.com/</link>
        |  <item>
        |    <title>Test 092</title>
        |    <link>https://reason.com/t/</link>
        |    <category>News</category>
        |  </item>
        |</channel>
        |</rss>""".stripMargin

    val rss091Xml =
      """<?xml version="1.0" encoding="ISO-8859-1"?>
        |<rss version="0.91">
        |<channel>
        |  <title>WriteTheWeb</title>
        |  <link>http://writetheweb.com</link>
        |  <description>News for web writers</description>
        |  <language>en-us</language>
        |  <item>
        |    <title>Giving the world a piece of your mind</title>
        |    <link>http://writetheweb.com/read.php?item=24</link>
        |    <description>The web is a great medium for self-expression.</description>
        |  </item>
        |</channel>
        |</rss>""".stripMargin

    val rss10Xml =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#"
        |         xmlns="http://purl.org/rss/1.0/"
        |         xmlns:dc="http://purl.org/dc/elements/1.1/">
        |  <channel rdf:about="https://example.com/rss10">
        |    <title>RSS 1.0 Feed</title>
        |    <link>https://example.com/</link>
        |    <description>Sample RSS 1.0</description>
        |    <items>
        |      <rdf:Seq>
        |        <rdf:li rdf:resource="https://example.com/entry/1"/>
        |      </rdf:Seq>
        |    </items>
        |  </channel>
        |  <item rdf:about="https://example.com/entry/1">
        |    <title>RSS 1.0 Item</title>
        |    <link>https://example.com/entry/1</link>
        |    <description>Item description</description>
        |    <dc:date>2024-01-01T12:00:00Z</dc:date>
        |  </item>
        |</rdf:RDF>""".stripMargin

    val atomXml =
      """<?xml version="1.0" encoding="utf-8"?>
        |<feed xmlns="http://www.w3.org/2005/Atom">
        |  <title>Sample Atom</title>
        |  <link href="https://example.com/"/>
        |  <updated>2024-01-01T12:00:00Z</updated>
        |  <id>urn:uuid:60a76c80-d399-11d9-b93C-0003939e0af6</id>
        |  <entry>
        |    <title>Atom Entry</title>
        |    <link href="https://example.com/entry/atom1"/>
        |    <id>urn:uuid:1225c695-cfb8-4ebb-aaaa-80da344efa6a</id>
        |    <updated>2024-01-01T12:00:00Z</updated>
        |    <summary>Atom summary</summary>
        |    <category term="Tech" label="Technology"/>
        |    <author><name>John Doe</name><email>john@example.com</email></author>
        |  </entry>
        |</feed>""".stripMargin

    for xml <- List(rss2Xml, rss092Xml, rss091Xml, rss10Xml, atomXml) do
      val bytes = xml.getBytes(StandardCharsets.UTF_8)
      val parsed = press.backend.feed.RssParser.parse(bytes)
      if parsed.isLeft then throw RuntimeException(s"RssParser failed in NativeAgentExercise: $parsed")
      val input = com.rometools.rome.io.SyndFeedInput()
      val feed = input.build(com.rometools.rome.io.XmlReader(java.io.ByteArrayInputStream(bytes)))
      val _ = feed.toString
      val _ = feed.hashCode()
      val _ = feed.equals(feed)
      import scala.jdk.CollectionConverters.*
      for entry <- feed.getEntries.asScala do
        val _ = entry.toString
        val _ = entry.hashCode()
        val _ = entry.equals(entry)
        val _ = entry.getTitle
        val _ = entry.getLink
        val _ = entry.getAuthor
        val _ = entry.getPublishedDate
        val _ = entry.getUpdatedDate
        val _ = entry.getContents
        val _ = entry.getDescription
        val _ = entry.getEnclosures
        if entry.isInstanceOf[com.rometools.rome.feed.CopyFrom] then
          val _ = entry.asInstanceOf[com.rometools.rome.feed.CopyFrom].getInterface
        for cat <- entry.getCategories.asScala do
          val _ = cat.toString
          val _ = cat.hashCode()
          val _ = cat.equals(cat)
          val _ = cat.getName
          val _ = cat.getTaxonomyUri
          if cat.isInstanceOf[com.rometools.rome.feed.CopyFrom] then
            val _ = cat.asInstanceOf[com.rometools.rome.feed.CopyFrom].getInterface

  private def exercisePressRoutes(): Unit =
    val adminAuth = Map("Authorization" -> basicAuth("admin", "secret12"))
    val eventsTokenBody = postJson("/rest/user/events/token", "{}", adminAuth)
    val eventsToken = jsonField(eventsTokenBody, "token")
    if eventsToken.nonEmpty then
      val _ = getAllowError(s"/rest/ui/events?token=${urlEnc(eventsToken)}-invalid", Map.empty)
    val _ = get("/rest/user/profile", adminAuth)
    val _ = get("/rest/admin/user/getAll", adminAuth)
    val _ = get("/rest/admin/metrics", adminAuth)
    val _ = postJson(
      "/rest/category/add",
      """{"parentId":null,"name":"Native Agent Category","position":0}""",
      adminAuth
    )
    val _ = get("/rest/category/get", adminAuth)
    val _ = get("/rest/category/unreadCount", adminAuth)
    val _ = get("/rest/category/entries?id=all&readType=all&offset=0&limit=10&includeContent=true", adminAuth)
    val _ = get("/rest/category/entriesAsFeed?id=all&readType=all&offset=0&limit=10", adminAuth)
    val _ = postJson("/rest/category/modify", """{"id":"all","title":"All Entries"}""", adminAuth)
    val _ = postJson(
      "/rest/category/mark",
      """{"id":"all","as":"read","olderThan":null}""",
      adminAuth
    )
    val _ = postJsonAllowError(
      "/rest/feed/fetch",
      """{"url":"http://127.0.0.1:9/unreachable.xml"}""",
      adminAuth
    )
    val _ = getAllowError("/rest/feed/entries?id=999999&readType=all&offset=0&limit=5&includeContent=false", adminAuth)
    val _ = getAllowError("/rest/feed/entriesAsFeed?id=999999&readType=all&offset=0&limit=5", adminAuth)
    val _ = getAllowError("/rest/feed/refresh?id=999999", adminAuth)
    val _ = getAllowError("/rest/feed/favicon/999999", adminAuth)
    val _ = getAllowError("/rest/feed/get/999999", adminAuth)
    val _ = get("/rest/feed/export", adminAuth)
    val _ = postJson(
      "/rest/feed/modify",
      """{"id":999999,"title":"Missing Feed","folder":"all","position":0}""",
      adminAuth
    )
    val _ = postJson(
      "/rest/feed/unsubscribe",
      """{"id":999999}""",
      adminAuth
    )
    val _ = postJson(
      "/rest/feed/mark",
      """{"id":"999999","as":"read","olderThan":null}""",
      adminAuth
    )
    val _ = getAllowError("/rest/entry/get?id=tag:google.com,2005:reader/item/deadbeef", adminAuth)
    val _ = postJson(
      "/rest/entry/mark",
      """{"id":"tag:google.com,2005:reader/item/deadbeef","as":"read","olderThan":null}""",
      adminAuth
    )
    val _ = postJson(
      "/rest/entry/markMultiple",
      """{"ids":["tag:google.com,2005:reader/item/deadbeef"],"as":"read"}""",
      adminAuth
    )
    val _ = postJson(
      "/rest/entry/star",
      """{"id":"tag:google.com,2005:reader/item/deadbeef","starred":true}""",
      adminAuth
    )
    val _ = postJson(
      "/rest/entry/tag",
      """{"entryId":"tag:google.com,2005:reader/item/deadbeef","tag":"native-agent"}""",
      adminAuth
    )
    val _ = get("/rest/entry/tags", adminAuth)
    val _ = getAllowError("/rest/server/proxy?u=http://127.0.0.1:9/not-available", adminAuth)

  private def waitUntilReady(): Unit =
    val maxAttempts = 60
    var attempt = 0
    var ready = false
    while !ready && attempt < maxAttempts do
      attempt += 1
      try
        val _ = get("/rest/server/get", Map.empty)
        ready = true
      catch
        case NonFatal(_) =>
          Thread.sleep(1000)
    if !ready then throw RuntimeException("backend did not become ready in time")

  private def basicAuth(user: String, pass: String): String =
    val token = Base64.getEncoder.encodeToString(s"$user:$pass".getBytes(StandardCharsets.UTF_8))
    s"Basic $token"

  private def urlEnc(v: String): String =
    URLEncoder.encode(v, StandardCharsets.UTF_8)

  private def pickFreePort(): Int =
    val socket = ServerSocket(0)
    try socket.getLocalPort
    finally socket.close()

  private def jsonField(json: String, field: String): String =
    val pattern = ("\"" + field + "\"\\s*:\\s*\"([^\"]+)\"").r
    pattern.findFirstMatchIn(json).map(_.group(1)).getOrElse("")

  private def get(path: String, headers: Map[String, String] = Map.empty): String =
    val (status, body) = getAllowError(path, headers)
    if status >= 400 then
      throw RuntimeException(s"GET $path failed status=$status body=$body")
    body

  private def getAllowError(path: String, headers: Map[String, String]): (Int, String) =
    val req =
      headers.foldLeft(
        HttpRequest.newBuilder()
          .uri(URI.create(baseUrl + path))
          .GET()
      )((acc, h) => acc.header(h._1, h._2)).build()
    val res = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    (res.statusCode(), res.body())

  private def postJson(path: String, body: String, headers: Map[String, String]): String =
    val (status, responseBody) = postJsonAllowError(path, body, headers)
    if status >= 500 then
      throw RuntimeException(s"POST $path failed status=$status body=$responseBody")
    responseBody

  private def postJsonAllowError(path: String, body: String, headers: Map[String, String]): (Int, String) =
    val req0 = HttpRequest
      .newBuilder()
      .uri(URI.create(baseUrl + path))
      .header("Content-Type", "application/json")
      .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
    val req = headers.foldLeft(req0)((acc, h) => acc.header(h._1, h._2)).build()
    val res = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    (res.statusCode(), res.body())

  private def postForm(path: String, body: String, headers: Map[String, String]): String =
    val req0 = HttpRequest
      .newBuilder()
      .uri(URI.create(baseUrl + path))
      .header("Content-Type", "application/x-www-form-urlencoded")
      .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
    val req = headers.foldLeft(req0)((acc, h) => acc.header(h._1, h._2)).build()
    val res = client.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8))
    if res.statusCode() >= 400 then
      throw RuntimeException(s"POST form $path failed status=${res.statusCode()} body=${res.body()}")
    res.body()
