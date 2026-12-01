package press.backend.repository.jdbc

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

@RunWith(classOf[JUnitRunner])
final class EntryRefSpec extends AnyFunSuite, Matchers:

  test("parse decodes synthetic entry IDs and trims surrounding whitespace"):
    EntryRef.parse("e-42-7") shouldBe Some(EntryRef.Synthetic(42L, 7L))
    EntryRef.parse("  e-100-200 \t ") shouldBe Some(EntryRef.Synthetic(100L, 200L))
    EntryRef.Synthetic(42L, 7L).wireId shouldBe "e-42-7"

  test("parse decodes numeric status IDs and renders wireId"):
    EntryRef.parse("12345") shouldBe Some(EntryRef.Status(12345L))
    EntryRef.parse(" 0 ") shouldBe Some(EntryRef.Status(0L))
    EntryRef.Status(12345L).wireId shouldBe "12345"

  test("parse rejects malformed, negative, empty, and overflowing IDs"):
    val invalid = List(
      "",
      "   ",
      "-1",
      "e-1",
      "e-1-2-3",
      "e--2",
      "e-abc-1",
      "e-9999999999999999999999-1",
      "e-1-9999999999999999999999",
      "9999999999999999999999",
      "abc",
      "123abc"
    )
    for raw <- invalid do
      withClue(s"raw='$raw'"):
        EntryRef.parse(raw) shouldBe None
