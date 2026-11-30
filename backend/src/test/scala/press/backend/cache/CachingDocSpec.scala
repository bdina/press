package press.backend.cache

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

@RunWith(classOf[JUnitRunner])
final class CachingDocSpec extends AnyFunSuite, Matchers:
  private def resolveUnderRepo(first: String, more: String*): Path =
    val suffix = Path.of(first, more*)
    val cwd = Path.of("").toAbsolutePath.normalize
    Seq(
      cwd.resolve(suffix),
      cwd.resolve("..").resolve(suffix).normalize,
      cwd.resolve("../..").resolve(suffix).normalize
    ).find(Files.exists(_)).getOrElse:
      fail(s"could not find $suffix from $cwd")

  test("ARCHITECTURE.md documents in-memory caching subsystem and cached tiers"):
    val archPath = resolveUnderRepo("docs", "ARCHITECTURE.md")
    val content = Files.readString(archPath, StandardCharsets.UTF_8)

    assert(content.contains("## In-memory caching architecture"), "ARCHITECTURE.md should contain caching section")
    assert(content.contains("LruCache"), "ARCHITECTURE.md should document LruCache")
    assert(content.contains("entryContent"), "ARCHITECTURE.md should document entryContent cache")
    assert(content.contains("entryGuid"), "ARCHITECTURE.md should document entryGuid cache")
    assert(content.contains("userSettings"), "ARCHITECTURE.md should document userSettings cache")
    assert(content.contains("categoryTree"), "ARCHITECTURE.md should document categoryTree cache")
    assert(content.contains("unreadStats"), "ARCHITECTURE.md should document unreadStats cache")
    assert(content.contains("userAuthBasic"), "ARCHITECTURE.md should document userAuthBasic cache")
    assert(content.contains("userAuthApiKey"), "ARCHITECTURE.md should document userAuthApiKey cache")
    assert(content.contains("feedHttpState"), "ARCHITECTURE.md should document feedHttpState cache")
    assert(content.contains("press.cache"), "ARCHITECTURE.md should document press.cache configuration")
    assert(content.contains("H2 MVStore"), "ARCHITECTURE.md should document H2 write optimization")
    assert(content.contains("COMPRESS=TRUE"), "ARCHITECTURE.md should document COMPRESS=TRUE")
    assert(content.contains("WRITE_DELAY=10000"), "ARCHITECTURE.md should document WRITE_DELAY=10000")

  test("DATA_MODEL.md cross-references in-memory caching architecture"):
    val dataModelPath = resolveUnderRepo("docs", "DATA_MODEL.md")
    val content = Files.readString(dataModelPath, StandardCharsets.UTF_8)

    assert(
      content.contains("ARCHITECTURE.md#in-memory-caching-architecture"),
      "DATA_MODEL.md should link to caching architecture in ARCHITECTURE.md"
    )
