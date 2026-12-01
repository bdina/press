package press.backend.api

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner
import press.backend.api.JsonFormats.given
import press.backend.api.dto.*
import spray.json.*

@RunWith(classOf[JUnitRunner])
final class JsonFormatsSpec extends AnyFunSuite, Matchers:

  test("Settings preserves defaults, clears on null/empty string, and round-trips"):
    val emptyObj = "{}".parseJson.convertTo[Settings]
    emptyObj shouldBe Settings.defaultStored

    val patched =
      """{"readingMode":"ALL","customCss":"","primaryColor":null,"treeRootLabel":"My Feeds","scrollSpeed":null}"""
        .parseJson
        .convertTo[Settings]
    patched.readingMode shouldBe "ALL"
    patched.customCss shouldBe None
    patched.primaryColor shouldBe None
    patched.treeRootLabel shouldBe Some("My Feeds")
    patched.scrollSpeed shouldBe None
    patched.toJson.convertTo[Settings] shouldBe patched

  test("FeedModificationRequest preserves tri-state filter and rejects invalid filter type"):
    val absent = """{"id":5,"name":"News"}""".parseJson.convertTo[FeedModificationRequest]
    absent.filter shouldBe None
    absent.name shouldBe Some("News")

    val cleared = """{"id":5,"filter":null}""".parseJson.convertTo[FeedModificationRequest]
    cleared.filter shouldBe Some(None)

    val set = """{"id":5,"filter":"scala","pushNotificationsEnabled":true,"autoMarkAsReadAfterDays":14}"""
      .parseJson
      .convertTo[FeedModificationRequest]
    set.filter shouldBe Some(Some("scala"))
    set.pushNotificationsEnabled shouldBe Some(true)
    set.autoMarkAsReadAfterDays shouldBe Some(14)
    set.toJson.convertTo[FeedModificationRequest] shouldBe set

    val ex = intercept[DeserializationException]:
      """{"id":5,"filter":123}""".parseJson.convertTo[FeedModificationRequest]
    ex.getMessage should include("filter must be string or null")

  test("ProfileModificationRequest maps null email to empty string and rejects legacy readerApiPassword"):
    val req = """{"currentPassword":"secret","email":null,"generateReaderApiPassword":true}"""
      .parseJson
      .convertTo[ProfileModificationRequest]
    req.currentPassword shouldBe "secret"
    req.email shouldBe Some("")
    req.generateReaderApiPassword shouldBe Some(true)

    val ex = intercept[DeserializationException]:
      """{"currentPassword":"secret","readerApiPassword":"legacy"}""".parseJson.convertTo[ProfileModificationRequest]
    ex.getMessage should include("readerApiPassword is no longer supported")

  test("AdminSaveUserRequest handles tri-state fullName, clearable email, and ignores invalid fullName type"):
    val cleared = """{"name":"alice","email":null,"fullName":null,"expirePassword":true}"""
      .parseJson
      .convertTo[AdminSaveUserRequest]
    cleared.email shouldBe Some("")
    cleared.fullName shouldBe Some(None)
    cleared.expirePassword shouldBe Some(true)

    val badFullName = """{"name":"bob","fullName":42}""".parseJson.convertTo[AdminSaveUserRequest]
    badFullName.fullName shouldBe None

    val setFullName = """{"id":7,"name":"carol","email":"carol@example.com","fullName":"Carol","admin":false}"""
      .parseJson
      .convertTo[AdminSaveUserRequest]
    setFullName.id shouldBe Some(7L)
    setFullName.email shouldBe Some("carol@example.com")
    setFullName.fullName shouldBe Some(Some("Carol"))
    setFullName.toJson.convertTo[AdminSaveUserRequest] shouldBe setFullName

    val omittedEmail = """{"id":8,"name":"dave"}""".parseJson.convertTo[AdminSaveUserRequest]
    omittedEmail.email shouldBe None
    omittedEmail.toJson.asJsObject.fields("email") shouldBe JsNull

  test("Category, Entry, Entries, and list formats round-trip with null optional fields"):
    val sub = Subscription(
      id = Some(10L),
      name = Some("Feed A"),
      feedUrl = Some("https://example.com/rss"),
      message = None,
      errorCount = Some(0),
      lastRefresh = None,
      lastForceRefresh = None,
      unread = Some(3),
      categoryId = Some("2"),
      position = Some(1),
      filter = None
    )
    val cat = Category(
      id = "all",
      name = "Press",
      expanded = true,
      position = None,
      parentId = None,
      parentName = None,
      children = List(
        Category("2", "Tech", expanded = false, position = Some(0), parentId = None, parentName = None, Nil, List(sub))
      ),
      feeds = Nil
    )
    cat.toJson.convertTo[Category] shouldBe cat

    val entry = Entry(
      id = "e-1-10",
      guid = Some("g1"),
      title = Some("Hello"),
      url = Some("https://example.com/1"),
      read = false,
      starred = true,
      published = Some(1700000000000L),
      updated = None,
      tags = List("scala", "rss"),
      content = Some("<p>Hi</p>"),
      author = None,
      feedName = Some("Feed A"),
      feedUrl = Some("https://example.com/rss"),
      feedId = Some(10L),
      iconUrl = None
    )
    val entries = Entries(
      name = Some("Feed A"),
      feedLink = None,
      message = None,
      errorCount = Some(0),
      offset = 0,
      limit = 20,
      hasMore = true,
      timestamp = 1700000005000L,
      ignoredReadStatus = false,
      entries = List(entry)
    )
    entries.toJson.convertTo[Entries] shouldBe entries

    val counts = List(UnreadCount(10L, 3), UnreadCount(2L, 3))
    counts.toJson.convertTo[List[UnreadCount]] shouldBe counts
    intercept[DeserializationException]:
      "{}".parseJson.convertTo[List[UnreadCount]]
    intercept[DeserializationException]:
      "{}".parseJson.convertTo[List[UserModel]]
