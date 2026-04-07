package press.frontend.reader

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.*

final class ReaderNavigationSpec extends AnyFunSuite, Matchers:

  test("entryIdsFromEntriesJson preserves order"):
    val j = Obj("entries" -> Arr(Obj("id" -> "a"), Obj("id" -> "b"), Obj("id" -> 3)))
    ReaderNavigation.entryIdsFromEntriesJson(j) shouldBe List("a", "b", "3")

  test("entryIdsFromEntriesJson skips entries without id"):
    val j = Obj("entries" -> Arr(Obj("id" -> "x"), Obj("title" -> "no id")))
    ReaderNavigation.entryIdsFromEntriesJson(j) shouldBe List("x")

  test("nextEntryId from none selects first"):
    ReaderNavigation.nextEntryId(List("a", "b"), None) shouldBe Some("a")

  test("nextEntryId advances"):
    ReaderNavigation.nextEntryId(List("a", "b", "c"), Some("b")) shouldBe Some("c")

  test("nextEntryId at end stays none"):
    ReaderNavigation.nextEntryId(List("a", "b"), Some("b")) shouldBe None

  test("nextEntryId unknown current falls back to first"):
    ReaderNavigation.nextEntryId(List("a", "b"), Some("z")) shouldBe Some("a")

  test("prevEntryId from none is none"):
    ReaderNavigation.prevEntryId(List("a", "b"), None) shouldBe None

  test("prevEntryId steps back"):
    ReaderNavigation.prevEntryId(List("a", "b", "c"), Some("c")) shouldBe Some("b")

  test("prevEntryId at start is none"):
    ReaderNavigation.prevEntryId(List("a", "b"), Some("a")) shouldBe None

  test("readerShortcutFromKeys j is NextEntry"):
    ReaderKeyboard.readerShortcutFromKeys("j", false, false, false, false) shouldBe ReaderShortcutAction.NextEntry

  test("readerShortcutFromKeys shift+a is MarkAllRead"):
    ReaderKeyboard.readerShortcutFromKeys("A", true, false, false, false) shouldBe ReaderShortcutAction.MarkAllRead

  test("readerShortcutFromKeys ctrl blocks"):
    ReaderKeyboard.readerShortcutFromKeys("j", false, true, false, false) shouldBe ReaderShortcutAction.None
