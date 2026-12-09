package press.backend.repository.jdbc

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import scala.jdk.CollectionConverters.*

@RunWith(classOf[JUnitRunner])
final class ResourceIdSpec extends AnyFunSuite, Matchers:
  test("newId generates RFC 9562 UUIDv7 with version 7 and variant 2"):
    val ids = Vector.fill(500)(ResourceId.newId())
    ids.distinct.size shouldBe 500
    ids.foreach: id =>
      id.version() shouldBe 7
      id.variant() shouldBe 2

  test("newUuidV7 is strictly monotonic in lexical order across same-millisecond bursts"):
    val fixedMs = 1_750_000_000_000L
    val ids = Vector.fill(5000)(ResourceId.newUuidV7(fixedMs))
    ids.distinct.size shouldBe 5000
    ids.foreach: id =>
      id.version() shouldBe 7
      id.variant() shouldBe 2
    val strings = ids.map(_.toString)
    strings shouldBe strings.sorted

  test("newId produces unique RFC 9562 UUIDv7 values under concurrency"):
    val threads = 8
    val perThread = 500
    val pool = Executors.newFixedThreadPool(threads)
    try
      val tasks: java.util.List[Callable[Vector[UUID]]] =
        (1 to threads).map(_ => (() => Vector.fill(perThread)(ResourceId.newId())): Callable[Vector[UUID]]).asJava
      val all = pool.invokeAll(tasks).asScala.flatMap(_.get()).toVector
      all.size shouldBe threads * perThread
      all.distinct.size shouldBe threads * perThread
      all.foreach: id =>
        id.version() shouldBe 7
        id.variant() shouldBe 2
    finally
      pool.shutdownNow()
      ()

  test("parse accepts canonical lowercase and uppercase UUID strings with surrounding whitespace"):
    val id = ResourceId.newId()
    ResourceId.parse(id.toString) shouldBe Some(id)
    ResourceId.parse(s"  ${id.toString.toUpperCase}  ") shouldBe Some(id)

  test("parse rejects malformed, numeric, non-canonical, and SQL-like strings"):
    ResourceId.parse("") shouldBe None
    ResourceId.parse("   ") shouldBe None
    ResourceId.parse("1") shouldBe None
    ResourceId.parse("42") shouldBe None
    ResourceId.parse("all") shouldBe None
    ResourceId.parse("starred") shouldBe None
    ResourceId.parse("not-a-uuid") shouldBe None
    ResourceId.parse("0-0-0-0-0") shouldBe None
    ResourceId.parse("01900000000070008000000000000001") shouldBe None
    ResourceId.parse("01900000-0000-7000-8000-000000000001' OR '1'='1") shouldBe None
