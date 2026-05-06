package press.frontend.pages

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.Arr
import ujson.Obj
import ujson.Str

final class ReaderPageSpec extends AnyFunSuite, Matchers:
  test("auto-read timer uses default 2 seconds when no explicit setting is present"):
    val s = ReaderPage.settingsFrom(Obj())
    s.dwellSeconds shouldBe 2

  test("preview text is truncated to configured previewMaxChars"):
    ReaderPage.truncateText("abcdef", 4) shouldBe "abcd…"

  test("preview hides inline images when previewIncludeImages is disabled"):
    val s = ReaderPage.settingsFrom(Obj("previewIncludeImages" -> false))
    s.previewIncludeImages shouldBe false

  test("preview includes inline images when previewIncludeImages is enabled"):
    val s = ReaderPage.settingsFrom(Obj("previewIncludeImages" -> true))
    s.previewIncludeImages shouldBe true

  test("stripHtmlToText empty string"):
    ReaderPage.stripHtmlToText("") shouldBe ""

  test("full html preview content keeps image markup when not truncated"):
    val html = """<p>full body</p><img src="https://img.example/1.jpg" /><p>tail</p>"""
    ReaderPage.truncateText(html, 10_000_000) should include("<img")

  test("subscription favicon URL uses resolver for feed hostname"):
    ReaderPage.subscriptionFaviconUrl("https://reason.com/feed/rss") shouldBe Some(
      "https://www.google.com/s2/favicons?domain=reason.com&sz=32"
    )

  test("subscription favicon URL absent for invalid feed URL"):
    ReaderPage.subscriptionFaviconUrl("not-a-url") shouldBe None

  test("parse ui update signal extracts tree and entries changes"):
    ReaderPage.parseUiUpdateSignal("""{"treeChanged":true,"entriesChanged":false}""") shouldBe
      Some((true, false))

  test("parse ui update signal ignores heartbeat events"):
    ReaderPage.parseUiUpdateSignal("""{"heartbeat":true,"treeChanged":true,"entriesChanged":true}""") shouldBe None

  test("parse ui update signal accepts full server sse json payload"):
    ReaderPage.parseUiUpdateSignal(
      """{"treeChanged":false,"entriesChanged":true,"source":"greader.editTag","heartbeat":false}"""
    ) shouldBe Some((false, true))

  test("layout mode resolves by viewport width breakpoints"):
    ReaderPage.layoutModeNameForWidth(1500) shouldBe "Wide"
    ReaderPage.layoutModeNameForWidth(1100) shouldBe "Medium"
    ReaderPage.layoutModeNameForWidth(800) shouldBe "Compact"

  test("compact layout collapses side panes into stacked flow"):
    val (subscriptionPx, listingPx) = ReaderPage.effectivePaneWidthsFor(860, 260, 520, subscriptionCollapsed = false)
    subscriptionPx shouldBe 0
    listingPx shouldBe 0

  test("wide layout preserves pane minimums within viewport constraints"):
    val (subscriptionPx, listingPx) = ReaderPage.effectivePaneWidthsFor(1600, 120, 150, subscriptionCollapsed = false)
    subscriptionPx should be >= 180
    listingPx should be >= 280

  test("entry ids from entries json keeps only valid ids"):
    val entries = Obj(
      "entries" -> Arr(
        Obj("id" -> Str("a")),
        Obj("id" -> 12),
        Obj("id" -> Obj("bad" -> Str("x"))),
        Obj("title" -> Str("missing id"))
      )
    )
    ReaderPage.entryIdsFromEntriesJson(Some(entries)) shouldBe Vector("a", "12")

  test("reconcile selection removes ids not in current listing"):
    val (selected, anchor) = ReaderPage.reconcileSelection(
      selected = Set("a", "b", "c"),
      anchor = Some("b"),
      visibleIds = Vector("b", "d")
    )
    selected shouldBe Set("b")
    anchor shouldBe Some("b")

  test("reconcile selection clears anchor when row disappears"):
    val (_, anchor) = ReaderPage.reconcileSelection(
      selected = Set("x"),
      anchor = Some("x"),
      visibleIds = Vector("a", "b")
    )
    anchor shouldBe None

  test("range selection selects forward interval from anchor"):
    ReaderPage.applyRangeSelection(
      visibleIds = Vector("a", "b", "c", "d"),
      selected = Set("a"),
      anchor = Some("a"),
      clickedId = "c",
      shouldSelect = true
    ) shouldBe Set("a", "b", "c")

  test("range selection selects backward interval from anchor"):
    ReaderPage.applyRangeSelection(
      visibleIds = Vector("a", "b", "c", "d"),
      selected = Set("d"),
      anchor = Some("d"),
      clickedId = "b",
      shouldSelect = true
    ) shouldBe Set("b", "c", "d")

  test("range selection removes interval when shouldSelect is false"):
    ReaderPage.applyRangeSelection(
      visibleIds = Vector("a", "b", "c", "d"),
      selected = Set("a", "b", "c", "d"),
      anchor = Some("a"),
      clickedId = "c",
      shouldSelect = false
    ) shouldBe Set("d")

  test("range selection no-op when anchor is missing"):
    ReaderPage.applyRangeSelection(
      visibleIds = Vector("a", "b", "c"),
      selected = Set("a"),
      anchor = None,
      clickedId = "c",
      shouldSelect = true
    ) shouldBe Set("a")

  test("mark multiple payload includes id and read entries"):
    val payload = ReaderPage.buildMarkMultiplePayload(Vector("x", "y"), readValue = true)
    val reqs = payload.obj("requests").arr
    reqs.length shouldBe 2
    reqs.head.obj("id").str shouldBe "x"
    reqs.head.obj("read").bool shouldBe true
    reqs(1).obj("id").str shouldBe "y"
