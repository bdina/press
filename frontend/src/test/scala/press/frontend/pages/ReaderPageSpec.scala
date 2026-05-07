package press.frontend.pages

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.Arr
import ujson.Num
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

  test("hasMoreFromPageSize true when page is full"):
    ReaderPage.hasMoreFromPageSize(pageEntryCount = 50, pageSize = 50) shouldBe true

  test("hasMoreFromPageSize false when page is partial"):
    ReaderPage.hasMoreFromPageSize(pageEntryCount = 12, pageSize = 50) shouldBe false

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

  test("keep locally visible when unread view focuses entry without multi-select"):
    ReaderPage.shouldKeepLocallyVisible("UNREAD", Some("a"), Set.empty, "a") shouldBe true

  test("keep locally visible when unread view multi-selects entry without focus"):
    ReaderPage.shouldKeepLocallyVisible("UNREAD", None, Set("a"), "a") shouldBe true

  test("do not keep locally visible when read type is ALL"):
    ReaderPage.shouldKeepLocallyVisible("ALL", Some("a"), Set("a"), "a") shouldBe false

  test("do not keep locally visible when read type is READ"):
    ReaderPage.shouldKeepLocallyVisible("READ", Some("a"), Set("a"), "a") shouldBe false

  test("do not keep locally visible when entry is neither focused nor selected"):
    ReaderPage.shouldKeepLocallyVisible("UNREAD", Some("b"), Set("c"), "a") shouldBe false

  private def entryRow(id: String, published: Long): Obj =
    Obj("id" -> Str(id), "published" -> Num(published.toDouble))

  test("splice entry by published descending inserts before older entries"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 30), entryRow("c", 10))))
    val row = entryRow("b", 20)
    val result = ReaderPage.spliceEntryByPublished(entries, row, "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry by published ascending inserts before newer entries"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 10), entryRow("c", 30))))
    val row = entryRow("b", 20)
    val result = ReaderPage.spliceEntryByPublished(entries, row, "ASC").get
    ReaderPage.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry by published is a no-op when id already in entries"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 10), entryRow("b", 20))))
    val row = entryRow("b", 99)
    val result = ReaderPage.spliceEntryByPublished(entries, row, "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b")

  test("splice entry appends when row published is missing"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 30), entryRow("b", 10))))
    val row = Obj("id" -> Str("c"))
    val result = ReaderPage.spliceEntryByPublished(entries, row, "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry appends when listing entries lack published timestamps"):
    val entries = Some(Obj("entries" -> Arr(Obj("id" -> Str("a")), Obj("id" -> Str("b")))))
    val row = entryRow("c", 25)
    val result = ReaderPage.spliceEntryByPublished(entries, row, "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry returns None when entries json is absent"):
    ReaderPage.spliceEntryByPublished(None, entryRow("a", 10), "DESC") shouldBe None

  test("splice entry returns None when entries field is missing"):
    ReaderPage.spliceEntryByPublished(Some(Obj("name" -> Str("press"))), entryRow("a", 10), "DESC") shouldBe None

  test("append entries dedup keeps existing order and appends unseen ids"):
    val existing = Some(Obj("entries" -> Arr(entryRow("a", 30), entryRow("b", 20))))
    val incoming = Obj("entries" -> Arr(entryRow("b", 20), entryRow("c", 10)))
    val merged = ReaderPage.appendEntriesDedupById(existing, incoming).get
    ReaderPage.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("a", "b", "c")

  test("append entries dedup uses incoming envelope when existing is empty"):
    val incoming = Obj("entries" -> Arr(entryRow("x", 2), entryRow("y", 1)))
    val merged = ReaderPage.appendEntriesDedupById(None, incoming).get
    ReaderPage.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("x", "y")

  test("pinned unread listing splices detail row when missing from feed json"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val detail = entryRow("a", 30)
    val r =
      ReaderPage.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("a"), "UNREAD", "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("a", "b")

  test("pinned unread listing leaves feed json when id already present"):
    val feed = Some(Obj("entries" -> Arr(entryRow("a", 30))))
    val detail = entryRow("a", 40)
    val r =
      ReaderPage.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("a"), "UNREAD", "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("a")

  test("pinned unread listing ignores detail when focused id does not match"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val detail = entryRow("a", 30)
    val r =
      ReaderPage.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("c"), "UNREAD", "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("b")

  test("pinned listing passes through when read type is ALL"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val detail = entryRow("a", 30)
    val r =
      ReaderPage.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("a"), "ALL", "DESC").get
    ReaderPage.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("b")

  test("pinned unread listing uses focused listing row when detail row is stale"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val staleDetail = entryRow("a", 30)
    val focusedListingRow = Some(entryRow("b", 20))
    val r =
      ReaderPage
        .entriesJsonWithPinnedUnreadRow(feed, Some(staleDetail), focusedListingRow, Some("b"), "UNREAD", "DESC")
        .get
    ReaderPage.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("b")
