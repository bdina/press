package press.frontend.reader

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.Arr
import ujson.Num
import ujson.Obj
import ujson.Str

final class ReaderEntryModelSpec extends AnyFunSuite, Matchers:
  test("auto-read timer uses default 2 seconds when no explicit setting is present"):
    val s = ReaderEntryModel.settingsFrom(Obj())
    s.dwellSeconds shouldBe 2

  test("preview text is truncated to configured previewMaxChars"):
    ReaderEntryModel.truncateText("abcdef", 4) shouldBe "abcd…"

  test("preview hides inline images when previewIncludeImages is disabled"):
    val s = ReaderEntryModel.settingsFrom(Obj("previewIncludeImages" -> false))
    s.previewIncludeImages shouldBe false

  test("preview includes inline images when previewIncludeImages is enabled"):
    val s = ReaderEntryModel.settingsFrom(Obj("previewIncludeImages" -> true))
    s.previewIncludeImages shouldBe true

  test("stripHtmlToText empty string"):
    ReaderEntryModel.stripHtmlToText("") shouldBe ""

  test("full html preview content keeps image markup when not truncated"):
    val html = """<p>full body</p><img src="https://img.example/1.jpg" /><p>tail</p>"""
    ReaderEntryModel.truncateText(html, 10_000_000) should include("<img")

  test("subscription favicon URL uses resolver for feed hostname"):
    ReaderEntryModel.subscriptionFaviconUrl("https://reason.com/feed/rss") shouldBe Some(
      "https://www.google.com/s2/favicons?domain=reason.com&sz=32"
    )

  test("subscription favicon URL absent for invalid feed URL"):
    ReaderEntryModel.subscriptionFaviconUrl("not-a-url") shouldBe None

  test("entry ids from entries json keeps only valid ids"):
    val entries = Obj(
      "entries" -> Arr(
        Obj("id" -> Str("a")),
        Obj("id" -> Num(12)),
        Obj("id" -> Obj("bad" -> Str("x"))),
        Obj("title" -> Str("missing id"))
      )
    )
    ReaderEntryModel.entryIdsFromEntriesJson(Some(entries)) shouldBe Vector("a", "12")

  test("hasMoreFromPageSize true when page is full"):
    ReaderEntryModel.hasMoreFromPageSize(pageEntryCount = 50, pageSize = 50) shouldBe true

  test("hasMoreFromPageSize false when page is partial"):
    ReaderEntryModel.hasMoreFromPageSize(pageEntryCount = 12, pageSize = 50) shouldBe false

  test("reconcile selection removes ids not in current listing"):
    val (selected, anchor) = ReaderEntryModel.reconcileSelection(
      selected = Set("a", "b", "c"),
      anchor = Some("b"),
      visibleIds = Vector("b", "d")
    )
    selected shouldBe Set("b")
    anchor shouldBe Some("b")

  test("reconcile selection clears anchor when row disappears"):
    val (_, anchor) = ReaderEntryModel.reconcileSelection(
      selected = Set("x"),
      anchor = Some("x"),
      visibleIds = Vector("a", "b")
    )
    anchor shouldBe None

  test("range selection selects forward interval from anchor"):
    ReaderEntryModel.applyRangeSelection(
      visibleIds = Vector("a", "b", "c", "d"),
      selected = Set("a"),
      anchor = Some("a"),
      clickedId = "c",
      shouldSelect = true
    ) shouldBe Set("a", "b", "c")

  test("range selection selects backward interval from anchor"):
    ReaderEntryModel.applyRangeSelection(
      visibleIds = Vector("a", "b", "c", "d"),
      selected = Set("d"),
      anchor = Some("d"),
      clickedId = "b",
      shouldSelect = true
    ) shouldBe Set("b", "c", "d")

  test("range selection removes interval when shouldSelect is false"):
    ReaderEntryModel.applyRangeSelection(
      visibleIds = Vector("a", "b", "c", "d"),
      selected = Set("a", "b", "c", "d"),
      anchor = Some("a"),
      clickedId = "c",
      shouldSelect = false
    ) shouldBe Set("d")

  test("range selection no-op when anchor is missing"):
    ReaderEntryModel.applyRangeSelection(
      visibleIds = Vector("a", "b", "c"),
      selected = Set("a"),
      anchor = None,
      clickedId = "c",
      shouldSelect = true
    ) shouldBe Set("a")

  test("mark multiple payload includes id and read entries"):
    val payload = ReaderEntryModel.buildMarkMultiplePayload(Vector("x", "y"), readValue = true)
    val reqs = payload.obj("requests").arr
    reqs.length shouldBe 2
    reqs.head.obj("id").str shouldBe "x"
    reqs.head.obj("read").bool shouldBe true
    reqs(1).obj("id").str shouldBe "y"

  test("keep locally visible when unread view focuses entry without multi-select"):
    ReaderEntryModel.shouldKeepLocallyVisible("UNREAD", Some("a"), Set.empty, "a") shouldBe true

  test("keep locally visible when unread view multi-selects entry without focus"):
    ReaderEntryModel.shouldKeepLocallyVisible("UNREAD", None, Set("a"), "a") shouldBe true

  test("do not keep locally visible when read type is ALL"):
    ReaderEntryModel.shouldKeepLocallyVisible("ALL", Some("a"), Set("a"), "a") shouldBe false

  test("do not keep locally visible when read type is READ"):
    ReaderEntryModel.shouldKeepLocallyVisible("READ", Some("a"), Set("a"), "a") shouldBe false

  test("do not keep locally visible when entry is neither focused nor selected"):
    ReaderEntryModel.shouldKeepLocallyVisible("UNREAD", Some("b"), Set("c"), "a") shouldBe false

  private def entryRow(id: String, published: Long): Obj =
    Obj("id" -> Str(id), "published" -> Num(published.toDouble))

  test("splice entry by published descending inserts before older entries"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 30), entryRow("c", 10))))
    val row = entryRow("b", 20)
    val result = ReaderEntryModel.spliceEntryByPublished(entries, row, "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry by published ascending inserts before newer entries"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 10), entryRow("c", 30))))
    val row = entryRow("b", 20)
    val result = ReaderEntryModel.spliceEntryByPublished(entries, row, "ASC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry by published is a no-op when id already in entries"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 10), entryRow("b", 20))))
    val row = entryRow("b", 99)
    val result = ReaderEntryModel.spliceEntryByPublished(entries, row, "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b")

  test("splice entry appends when row published is missing"):
    val entries = Some(Obj("entries" -> Arr(entryRow("a", 30), entryRow("b", 10))))
    val row = Obj("id" -> Str("c"))
    val result = ReaderEntryModel.spliceEntryByPublished(entries, row, "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry appends when listing entries lack published timestamps"):
    val entries = Some(Obj("entries" -> Arr(Obj("id" -> Str("a")), Obj("id" -> Str("b")))))
    val row = entryRow("c", 25)
    val result = ReaderEntryModel.spliceEntryByPublished(entries, row, "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(result)) shouldBe Vector("a", "b", "c")

  test("splice entry returns None when entries json is absent"):
    ReaderEntryModel.spliceEntryByPublished(None, entryRow("a", 10), "DESC") shouldBe None

  test("splice entry returns None when entries field is missing"):
    ReaderEntryModel.spliceEntryByPublished(Some(Obj("name" -> Str("press"))), entryRow("a", 10), "DESC") shouldBe None

  test("append entries dedup keeps existing order and appends unseen ids"):
    val existing = Some(Obj("entries" -> Arr(entryRow("a", 30), entryRow("b", 20))))
    val incoming = Obj("entries" -> Arr(entryRow("b", 20), entryRow("c", 10)))
    val merged = ReaderEntryModel.appendEntriesDedupById(existing, incoming).get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("a", "b", "c")

  test("append entries dedup uses incoming envelope when existing is empty"):
    val incoming = Obj("entries" -> Arr(entryRow("x", 2), entryRow("y", 1)))
    val merged = ReaderEntryModel.appendEntriesDedupById(None, incoming).get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("x", "y")

  test("pinned unread listing splices detail row when missing from feed json"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val detail = entryRow("a", 30)
    val r =
      ReaderEntryModel.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("a"), "UNREAD", "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("a", "b")

  test("pinned unread listing leaves feed json when id already present"):
    val feed = Some(Obj("entries" -> Arr(entryRow("a", 30))))
    val detail = entryRow("a", 40)
    val r =
      ReaderEntryModel.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("a"), "UNREAD", "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("a")

  test("pinned unread listing ignores detail when focused id does not match"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val detail = entryRow("a", 30)
    val r =
      ReaderEntryModel.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("c"), "UNREAD", "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("b")

  test("pinned listing passes through when read type is ALL"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val detail = entryRow("a", 30)
    val r =
      ReaderEntryModel.entriesJsonWithPinnedUnreadRow(feed, Some(detail), None, Some("a"), "ALL", "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("b")

  test("pinned unread listing uses focused listing row when detail row is stale"):
    val feed = Some(Obj("entries" -> Arr(entryRow("b", 20))))
    val staleDetail = entryRow("a", 30)
    val focusedListingRow = Some(entryRow("b", 20))
    val r =
      ReaderEntryModel
        .entriesJsonWithPinnedUnreadRow(feed, Some(staleDetail), focusedListingRow, Some("b"), "UNREAD", "DESC")
        .get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(r)) shouldBe Vector("b")

  private val feedUuid1 = "01900000-0000-7000-8000-000000000001"
  private val syn42 = s"e-42-$feedUuid1"
  private val syn41 = s"e-41-$feedUuid1"

  private def fullEntryRow(id: String, feedId: String, guid: String, published: Long, read: Boolean): Obj =
    Obj(
      "id" -> Str(id),
      "feedId" -> Str(feedId),
      "guid" -> Str(guid),
      "published" -> Num(published.toDouble),
      "read" -> ujson.Bool(read),
      "title" -> Str(s"Post $guid")
    )

  test("marking auto-read synthetic-id entry unread does not duplicate entry when server assigns numeric statusId"):
    val serverUnreadFeed = Some(
      Obj(
        "entries" -> Arr(
          fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = false),
          fullEntryRow(syn41, feedId = feedUuid1, guid = "guid-41", published = 100L, read = false)
        )
      )
    )
    val stalePinnedReadRow = Some(fullEntryRow(syn42, feedId = feedUuid1, guid = "guid-42", published = 200L, read = true))
    val freshDetail = Some(fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = false))

    val merged =
      ReaderEntryModel
        .entriesJsonWithPinnedUnreadRow(serverUnreadFeed, freshDetail, stalePinnedReadRow, Some(syn42), "UNREAD", "DESC")
        .get
    val entries = merged.obj("entries").arr
    entries.length shouldBe 2
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("999", syn41)
    entries.head.obj("read").bool shouldBe false

  test("pinned unread listing prefers canonical detail over stale synthetic focused row when missing from feed"):
    val serverUnreadFeed = Some(
      Obj("entries" -> Arr(fullEntryRow(syn41, feedId = feedUuid1, guid = "guid-41", published = 100L, read = false)))
    )
    val stalePinnedRow = Some(fullEntryRow(syn42, feedId = feedUuid1, guid = "guid-42", published = 200L, read = false))
    val canonicalReadDetail = Some(fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = true))

    val merged =
      ReaderEntryModel
        .entriesJsonWithPinnedUnreadRow(serverUnreadFeed, canonicalReadDetail, stalePinnedRow, Some(syn42), "UNREAD", "DESC")
        .get
    val entries = merged.obj("entries").arr
    entries.length shouldBe 2
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("999", syn41)
    entries.head.obj("read").bool shouldBe true

  test("appendEntriesDedupById deduplicates logical entry whose id transitioned from synthetic to numeric"):
    val existing = Some(
      Obj("entries" -> Arr(fullEntryRow(syn42, feedId = feedUuid1, guid = "guid-42", published = 200L, read = true)))
    )
    val incoming = Obj(
      "entries" -> Arr(
        fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = false),
        fullEntryRow(syn41, feedId = feedUuid1, guid = "guid-41", published = 100L, read = false)
      )
    )
    val merged = ReaderEntryModel.appendEntriesDedupById(existing, incoming).get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector(syn42, syn41)

  test("promoteEntryId upgrades synthetic id to numeric statusId and collapses duplicate logical rows"):
    val entries = Some(
      Obj(
        "entries" -> Arr(
          fullEntryRow(syn42, feedId = feedUuid1, guid = "guid-42", published = 200L, read = true),
          fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = false),
          fullEntryRow(syn41, feedId = feedUuid1, guid = "guid-41", published = 100L, read = false)
        )
      )
    )
    val canonical = fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = false)
    val promoted = ReaderEntryModel.promoteEntryId(entries, syn42, canonical).get
    val arr = promoted.obj("entries").arr
    arr.length shouldBe 2
    ReaderEntryModel.entryIdsFromEntriesJson(Some(promoted)) shouldBe Vector("999", syn41)
    arr.head.obj("read").bool shouldBe false

  test("reconcilePromotedId migrates focus, selection, and range anchor from synthetic to canonical id"):
    val (focused, selected, anchor) =
      ReaderEntryModel.reconcilePromotedId(
        focusedEntry = Some(syn42),
        selectedIds = Set(syn42, syn41),
        rangeAnchor = Some(syn42),
        oldId = syn42,
        canonicalId = "999"
      )
    focused shouldBe Some("999")
    selected shouldBe Set("999", syn41)
    anchor shouldBe Some("999")

  test("entriesJsonWithRetainedReadRows keeps multiple read items in place across server UNREAD syncs"):
    val rowA = fullEntryRow("901", feedId = feedUuid1, guid = "guid-a", published = 300L, read = false)
    val rowB = fullEntryRow("902", feedId = feedUuid1, guid = "guid-b", published = 200L, read = false)
    val rowC = fullEntryRow("903", feedId = feedUuid1, guid = "guid-c", published = 100L, read = false)

    val retained1 = ReaderEntryModel.upsertRetainedReadRow(Vector.empty, rowA)
    val retained2 = ReaderEntryModel.upsertRetainedReadRow(retained1, rowB)
    val serverUnreadAfterSync = Some(Obj("entries" -> Arr(rowC)))

    val merged =
      ReaderEntryModel.entriesJsonWithRetainedReadRows(serverUnreadAfterSync, retained2, "UNREAD", "DESC").get
    val arr = merged.obj("entries").arr
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("901", "902", "903")
    arr(0).obj("read").bool shouldBe true
    arr(1).obj("read").bool shouldBe true
    arr(2).obj("read").bool shouldBe false

    val ascMerged =
      ReaderEntryModel.entriesJsonWithRetainedReadRows(serverUnreadAfterSync, retained2, "UNREAD", "ASC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(ascMerged)) shouldBe Vector("903", "902", "901")

  test("entriesJsonWithRetainedReadRows overlays read state onto stale server row without duplicating"):
    val staleServerRow = fullEntryRow(syn42, feedId = feedUuid1, guid = "guid-42", published = 200L, read = false)
    val otherRow = fullEntryRow(syn41, feedId = feedUuid1, guid = "guid-41", published = 100L, read = false)
    val canonicalRetained = fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = true)

    val retained = ReaderEntryModel.upsertRetainedReadRow(Vector.empty, canonicalRetained)
    val merged =
      ReaderEntryModel
        .entriesJsonWithRetainedReadRows(Some(Obj("entries" -> Arr(staleServerRow, otherRow))), retained, "UNREAD", "DESC")
        .get
    val arr = merged.obj("entries").arr
    arr.length shouldBe 2
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("999", syn41)
    arr(0).obj("read").bool shouldBe true
    arr(1).obj("read").bool shouldBe false

  test("clearing retainedReadRows on explicit refresh excludes previously read items in UNREAD view"):
    val rowC = fullEntryRow("903", feedId = feedUuid1, guid = "guid-c", published = 100L, read = false)
    val refreshed =
      ReaderEntryModel.entriesJsonWithRetainedReadRows(Some(Obj("entries" -> Arr(rowC))), Vector.empty, "UNREAD", "DESC").get
    ReaderEntryModel.entryIdsFromEntriesJson(Some(refreshed)) shouldBe Vector("903")

  test("entriesJsonWithRetainedReadRows passes through unchanged for ALL and READ views"):
    val rowA = fullEntryRow("901", feedId = feedUuid1, guid = "guid-a", published = 300L, read = true)
    val rowC = fullEntryRow("903", feedId = feedUuid1, guid = "guid-c", published = 100L, read = false)
    val retained = ReaderEntryModel.upsertRetainedReadRow(Vector.empty, rowA)
    val base = Some(Obj("entries" -> Arr(rowC)))
    ReaderEntryModel.entriesJsonWithRetainedReadRows(base, retained, "ALL", "DESC") shouldBe base
    ReaderEntryModel.entriesJsonWithRetainedReadRows(base, retained, "READ", "DESC") shouldBe base

  test("promoteRetainedRow upgrades synthetic id, syncs starred, and drops row when marked unread"):
    val syntheticRow = fullEntryRow(syn42, feedId = feedUuid1, guid = "guid-42", published = 200L, read = true)
    val retained = ReaderEntryModel.upsertRetainedReadRow(Vector.empty, syntheticRow)

    val canonicalStarredRead = fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = true)
    canonicalStarredRead.obj.update("starred", ujson.Bool(true))
    val promoted = ReaderEntryModel.promoteRetainedRow(retained, syn42, canonicalStarredRead)
    promoted should have length 1
    ReaderEntryModel.entryIdString(promoted.head) shouldBe "999"
    promoted.head.obj("read").bool shouldBe true
    promoted.head.obj("starred").bool shouldBe true

    val canonicalUnread = fullEntryRow("999", feedId = feedUuid1, guid = "guid-42", published = 200L, read = false)
    ReaderEntryModel.promoteRetainedRow(promoted, "999", canonicalUnread) shouldBe Vector.empty

  test("removeRetainedRow and ensureEntryReadState restore a retained read post back to unread without flicker"):
    val rowA = fullEntryRow("999", feedId = feedUuid1, guid = "guid-a", published = 300L, read = true)
    val rowB = fullEntryRow("902", feedId = feedUuid1, guid = "guid-b", published = 200L, read = true)
    val rowC = fullEntryRow("903", feedId = feedUuid1, guid = "guid-c", published = 100L, read = false)
    val retained =
      ReaderEntryModel.upsertRetainedReadRow(ReaderEntryModel.upsertRetainedReadRow(Vector.empty, rowA), rowB)
    val serverEntries = Some(Obj("entries" -> Arr(rowC)))

    val nextRetained = ReaderEntryModel.removeRetainedRow(retained, "999", Some(rowA))
    val nextEntries =
      ReaderEntryModel.ensureEntryReadState(serverEntries, "999", Some(rowA), readValue = false, "DESC")
    val merged =
      ReaderEntryModel.entriesJsonWithRetainedReadRows(nextEntries, nextRetained, "UNREAD", "DESC").get
    val arr = merged.obj("entries").arr
    ReaderEntryModel.entryIdsFromEntriesJson(Some(merged)) shouldBe Vector("999", "902", "903")
    arr(0).obj("read").bool shouldBe false
    arr(1).obj("read").bool shouldBe true
    arr(2).obj("read").bool shouldBe false

  test("unreadCountInEntriesJson counts only unread entries for infinite-scroll pagination offset"):
    val entries = Some(
      Obj(
        "entries" -> Arr(
          fullEntryRow("1", feedUuid1, "g1", 300L, read = true),
          fullEntryRow("2", feedUuid1, "g2", 200L, read = false),
          fullEntryRow("3", feedUuid1, "g3", 100L, read = false)
        )
      )
    )
    ReaderEntryModel.unreadCountInEntriesJson(entries) shouldBe 2
