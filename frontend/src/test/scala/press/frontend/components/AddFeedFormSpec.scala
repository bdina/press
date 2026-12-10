package press.frontend.components

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

final class AddFeedFormSpec extends AnyFunSuite, Matchers:

  test("formatFetchError embeds attempted URL into standard fetch error messages"):
    AddFeedForm.formatFetchError(
      "https://unhwildcats.com/rss.aspx",
      "We couldn't load this feed: empty response body (not an RSS or Atom feed)"
    ) shouldBe "We couldn't load https://unhwildcats.com/rss.aspx: empty response body (not an RSS or Atom feed)"

  test("formatFetchError embeds attempted URL into parse error messages"):
    AddFeedForm.formatFetchError(
      "https://example.com/bad",
      "This URL doesn't look like a valid RSS or Atom feed. parse failed"
    ) shouldBe "https://example.com/bad doesn't look like a valid RSS or Atom feed. parse failed"

  test("formatFetchError appends URL for generic messages without duplicating"):
    AddFeedForm.formatFetchError("https://example.com/feed", "already subscribed") shouldBe
      "already subscribed (https://example.com/feed)"
    AddFeedForm.formatFetchError(
      "https://example.com/feed",
      "Could not reach https://example.com/feed"
    ) shouldBe "Could not reach https://example.com/feed"
    AddFeedForm.formatFetchError("   ", "Enter a feed URL.") shouldBe "Enter a feed URL."
