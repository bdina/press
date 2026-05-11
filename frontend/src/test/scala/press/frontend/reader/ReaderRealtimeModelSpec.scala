package press.frontend.reader

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

final class ReaderRealtimeModelSpec extends AnyFunSuite, Matchers:
  test("parse ui update signal extracts tree and entries changes"):
    ReaderRealtimeModel.parseUiUpdateSignal("""{"treeChanged":true,"entriesChanged":false}""") shouldBe
      Some((true, false))

  test("parse ui update signal ignores heartbeat events"):
    ReaderRealtimeModel.parseUiUpdateSignal("""{"heartbeat":true,"treeChanged":true,"entriesChanged":true}""") shouldBe None

  test("parse ui update signal accepts full server sse json payload"):
    ReaderRealtimeModel.parseUiUpdateSignal(
      """{"treeChanged":false,"entriesChanged":true,"source":"greader.editTag","heartbeat":false}"""
    ) shouldBe Some((false, true))
