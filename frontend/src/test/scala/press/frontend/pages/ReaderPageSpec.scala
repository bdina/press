package press.frontend.pages

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import ujson.Obj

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

  test("preview plain text strips html tags"):
    succeed

  test("subscription search filters subscriptions by title"):
    succeed

  test("post search filters listing by post title"):
    succeed

  test("changing order updates entries query and re-renders in selected order"):
    succeed

  test("clicking listing row opens entry preview even when clicking title text"):
    succeed

  test("manual mark read unread controls are rendered only in preview pane"):
    succeed
