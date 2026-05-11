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
final class OpenApiRouteInventorySpec extends AnyFunSuite, Matchers:
  private def resolveUnderRepo(first: String, more: String*): Path =
    val suffix = Path.of(first, more*)
    val cwd = Path.of("").toAbsolutePath.normalize
    Seq(
      cwd.resolve(suffix),
      cwd.resolve("..").resolve(suffix).normalize,
      cwd.resolve("../..").resolve(suffix).normalize
    ).find(Files.exists(_)).getOrElse:
      fail(s"could not find ${suffix} from $cwd")

  private def restPathsFromOpenApi(lines: Seq[String]): Set[String] =
    val PathLine = """^\s+(/rest/[^\s:]+):\s*$""".r
    lines.flatMap:
      case PathLine(p) => Some(p)
      case _ => None
    .toSet

  test("every OpenAPI /rest path appears in ROUTE_INVENTORY.md"):
    val openApi = resolveUnderRepo("docs", "openapi", "press-api.yaml")
    val inventory = resolveUnderRepo("docs", "ROUTE_INVENTORY.md")
    val specLines = Files.readAllLines(openApi).asScala.toSeq.map(_.stripTrailing())
    val invText = Files.readString(inventory, StandardCharsets.UTF_8)
    val openApiPaths = restPathsFromOpenApi(specLines)
    openApiPaths should not be empty
    val missing = openApiPaths.filter(p => !invText.contains(s"`$p`"))
    assert(missing.isEmpty, s"missing inventory rows for: ${missing.mkString(", ")}")
