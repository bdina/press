package press.backend.repository.jdbc

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

import java.util.UUID

@RunWith(classOf[JUnitRunner])
final class EntryRefSpec extends AnyFunSuite, Matchers:
  private val subUuid1 = UUID.fromString("01900000-0000-7000-8000-000000000007")
  private val subUuid2 = UUID.fromString("01900000-0000-7000-8000-000000000200")

  test("parse decodes synthetic entry IDs with UUID subscription ids and trims surrounding whitespace"):
    EntryRef.parse(s"e-42-$subUuid1") shouldBe Some(EntryRef.Synthetic(42L, subUuid1))
    EntryRef.parse(s"  e-100-${subUuid2.toString.toUpperCase} \t ") shouldBe Some(EntryRef.Synthetic(100L, subUuid2))
    EntryRef.Synthetic(42L, subUuid1).wireId shouldBe s"e-42-$subUuid1"

  test("parse decodes numeric status IDs and renders wireId"):
    EntryRef.parse("12345") shouldBe Some(EntryRef.Status(12345L))
    EntryRef.parse(" 0 ") shouldBe Some(EntryRef.Status(0L))
    EntryRef.Status(12345L).wireId shouldBe "12345"

  test("parse rejects malformed, legacy numeric synthetic, negative, empty, and overflowing IDs"):
    val invalid = List(
      "",
      "   ",
      "-1",
      "e-1",
      "e-42-7",
      "e-1-2-3",
      s"e--$subUuid1",
      s"e-abc-$subUuid1",
      s"e-9999999999999999999999-$subUuid1",
      "e-1-not-a-uuid",
      "9999999999999999999999",
      "abc",
      "123abc"
    )
    for raw <- invalid do
      withClue(s"raw='$raw'"):
        EntryRef.parse(raw) shouldBe None
