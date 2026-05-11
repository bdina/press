package press.frontend.reader

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

final class ReaderLayoutModelSpec extends AnyFunSuite, Matchers:
  test("layout mode resolves by viewport width breakpoints"):
    ReaderLayoutModel.layoutModeNameForWidth(1500) shouldBe "Wide"
    ReaderLayoutModel.layoutModeNameForWidth(1100) shouldBe "Medium"
    ReaderLayoutModel.layoutModeNameForWidth(800) shouldBe "Compact"

  test("compact layout collapses side panes into stacked flow"):
    val (subscriptionPx, listingPx) =
      ReaderLayoutModel.effectivePaneWidthsFor(860, 260, 520, subscriptionCollapsed = false)
    subscriptionPx shouldBe 0
    listingPx shouldBe 0

  test("wide layout preserves pane minimums within viewport constraints"):
    val (subscriptionPx, listingPx) =
      ReaderLayoutModel.effectivePaneWidthsFor(1600, 120, 150, subscriptionCollapsed = false)
    subscriptionPx should be >= 180
    listingPx should be >= 280
