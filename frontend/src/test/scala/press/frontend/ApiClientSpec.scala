package press.frontend

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers

final class ApiClientSpec extends AnyFunSuite, Matchers:
  private val stubB64: String => String = s => s"b64($s)"

  test("selectAuthHeader prefers X-Press-Api-Key when preferApiKey is true even if Basic creds exist"):
    val choice = ApiClient.selectAuthHeader(
      creds = Some(("alice", "secret12")),
      apiKey = Some("  key-123  "),
      preferApiKey = true,
      base64Encode = stubB64
    )
    choice shouldBe AuthHeaderChoice.ApiKey("key-123")

  test("selectAuthHeader forces HTTP Basic when preferApiKey is false even if stale apiKey exists"):
    val choice = ApiClient.selectAuthHeader(
      creds = Some((" alice ", "secret12")),
      apiKey = Some("stale-key"),
      preferApiKey = false,
      base64Encode = stubB64
    )
    choice shouldBe AuthHeaderChoice.Basic("Basic b64(alice:secret12)")

  test("selectAuthHeader falls back to HTTP Basic when apiKey is missing or blank"):
    ApiClient.selectAuthHeader(
      creds = Some(("alice", "secret12")),
      apiKey = None,
      preferApiKey = true,
      base64Encode = stubB64
    ) shouldBe AuthHeaderChoice.Basic("Basic b64(alice:secret12)")

    ApiClient.selectAuthHeader(
      creds = Some(("alice", "secret12")),
      apiKey = Some("   "),
      preferApiKey = true,
      base64Encode = stubB64
    ) shouldBe AuthHeaderChoice.Basic("Basic b64(alice:secret12)")

  test("selectAuthHeader uses apiKey when Basic creds are absent and returns Anonymous when both absent"):
    ApiClient.selectAuthHeader(
      creds = None,
      apiKey = Some("key-only"),
      preferApiKey = false,
      base64Encode = stubB64
    ) shouldBe AuthHeaderChoice.ApiKey("key-only")

    ApiClient.selectAuthHeader(
      creds = None,
      apiKey = None,
      preferApiKey = true,
      base64Encode = stubB64
    ) shouldBe AuthHeaderChoice.Anonymous

    ApiClient.selectAuthHeader(
      creds = Some(("  ", "secret")),
      apiKey = Some(" "),
      preferApiKey = true,
      base64Encode = stubB64
    ) shouldBe AuthHeaderChoice.Anonymous

  test("encodeBasicValue encodes UTF-8 bytes before base64 encoding"):
    val encoded = ApiClient.encodeBasicValue("user", "p@ss", stubB64)
    encoded shouldBe "Basic b64(user:p@ss)"
