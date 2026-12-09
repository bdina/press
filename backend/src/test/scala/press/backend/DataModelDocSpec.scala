package press.backend

import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import scala.jdk.CollectionConverters.*

@RunWith(classOf[JUnitRunner])
final class DataModelDocSpec extends AnyFunSuite, Matchers:
  private def resolveUnderRepo(first: String, more: String*): Path =
    val suffix = Path.of(first, more*)
    val cwd = Path.of("").toAbsolutePath.normalize
    Seq(
      cwd.resolve(suffix),
      cwd.resolve("..").resolve(suffix).normalize,
      cwd.resolve("../..").resolve(suffix).normalize
    ).find(Files.exists(_)).getOrElse:
      fail(s"could not find ${suffix} from $cwd")

  test("DATA_MODEL.md documents all database tables"):
    val dataModelPath = resolveUnderRepo("docs", "DATA_MODEL.md")
    val content = Files.readString(dataModelPath, StandardCharsets.UTF_8).toLowerCase

    val expectedTables = Seq(
      "press_schema_version",
      "press_user",
      "user_role",
      "user_settings",
      "feed_category",
      "feed",
      "feed_subscription",
      "feed_entry",
      "feed_entry_content",
      "feed_entry_status",
      "feed_entry_tag",
      "greader_session"
    )

    for table <- expectedTables do
      assert(content.contains(s"### `$table`"), s"DATA_MODEL.md should contain table section for `$table`")

  test("DATA_MODEL.md documents all migration columns and indexes"):
    val dataModelPath = resolveUnderRepo("docs", "DATA_MODEL.md")
    val content = Files.readString(dataModelPath, StandardCharsets.UTF_8).toLowerCase

    val expectedColumns = Seq(
      "full_name",
      "password_change_required",
      "reader_api_password_hash",
      "reader_api_salt",
      "preview_auto_read_delay_seconds",
      "preview_max_chars",
      "preview_include_images",
      "tree_root_label",
      "filter",
      "auth_key"
    )

    for col <- expectedColumns do
      assert(content.contains(col), s"DATA_MODEL.md should document column `$col`")

    val expectedIndexes = Seq(
      "idx_feed_entry_feed_inserted_at",
      "idx_fes_user_entry",
      "idx_fes_user_starred"
    )

    for idx <- expectedIndexes do
      assert(content.contains(idx), s"DATA_MODEL.md should document index `$idx`")

  test("docs/db and backend migration resources are identical"):
    val docsDbDir = resolveUnderRepo("docs", "db")
    val backendResDir = resolveUnderRepo("backend", "src", "main", "resources", "db", "migration")

    val docFiles = Files.list(docsDbDir).iterator().asScala.map(_.getFileName.toString).filter(_.endsWith(".sql")).toSet
    val resFiles = Files.list(backendResDir).iterator().asScala.map(_.getFileName.toString).filter(_.endsWith(".sql")).toSet

    docFiles shouldBe resFiles

    for file <- docFiles do
      val docBytes = Files.readAllBytes(docsDbDir.resolve(file))
      val resBytes = Files.readAllBytes(backendResDir.resolve(file))
      assert(java.util.Arrays.equals(docBytes, resBytes), s"Migration file $file differs between docs/db and backend resources")

  test("MIGRATIONS.md catalogs migrations V001 through V010"):
    val migrationsDocPath = resolveUnderRepo("docs", "MIGRATIONS.md")
    val content = Files.readString(migrationsDocPath, StandardCharsets.UTF_8)

    assert(content.contains("V001 through V010"), "MIGRATIONS.md should note V001 through V010 mirror")
    for i <- 1 to 10 do
      val prefix = f"V$i%03d"
      assert(content.contains(prefix), s"MIGRATIONS.md should catalog migration $prefix")

  test("DATA_MODEL.md documents data volatility and change frequency profiles"):
    val dataModelPath = resolveUnderRepo("docs", "DATA_MODEL.md")
    val content = Files.readString(dataModelPath, StandardCharsets.UTF_8).toLowerCase

    assert(content.contains("data volatility and change frequency profiles"))
    assert(content.contains("data that never changes"))
    assert(content.contains("data that rarely changes"))
    assert(content.contains("data that frequently changes"))

