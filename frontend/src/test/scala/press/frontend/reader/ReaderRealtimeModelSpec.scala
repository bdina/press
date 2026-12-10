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

  test("shouldSyncOnFocus allows first sync and respects cooldown window"):
    ReaderRealtimeModel.shouldSyncOnFocus(None, 10000.0) shouldBe true
    ReaderRealtimeModel.shouldSyncOnFocus(Some(10000.0), 14999.0) shouldBe false
    ReaderRealtimeModel.shouldSyncOnFocus(Some(10000.0), 15000.0) shouldBe true
    ReaderRealtimeModel.shouldSyncOnFocus(Some(10000.0), 9000.0) shouldBe true

  test("shouldReconnectSse triggers when handle is missing, closed, or stale past heartbeat window"):
    ReaderRealtimeModel.shouldReconnectSse(hasHandle = false, isClosed = false, Some(10000.0), 11000.0) shouldBe true
    ReaderRealtimeModel.shouldReconnectSse(hasHandle = true, isClosed = true, Some(10000.0), 11000.0) shouldBe true
    ReaderRealtimeModel.shouldReconnectSse(hasHandle = true, isClosed = false, Some(10000.0), 69999.0) shouldBe false
    ReaderRealtimeModel.shouldReconnectSse(hasHandle = true, isClosed = false, Some(10000.0), 70000.0) shouldBe true
    ReaderRealtimeModel.shouldReconnectSse(hasHandle = true, isClosed = false, None, 10000.0) shouldBe false
