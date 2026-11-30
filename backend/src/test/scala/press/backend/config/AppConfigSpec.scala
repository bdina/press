package press.backend.config

import com.typesafe.config.ConfigFactory
import org.junit.runner.RunWith
import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import org.scalatestplus.junit.JUnitRunner

@RunWith(classOf[JUnitRunner])
final class AppConfigSpec extends AnyFunSuite, Matchers:
  test("resolveAppVersion prefers explicit configured version"):
    AppConfig.resolveAppVersion(
      configured = Some("1.2.3"),
      manifestVersion = Some("9.9.9"),
      resourceVersion = Some("8.8.8")
    ) shouldBe "1.2.3"

  test("resolveAppVersion falls back from unexpanded placeholder to manifest then version.properties"):
    AppConfig.resolveAppVersion(
      configured = Some("@press.app-version@"),
      manifestVersion = Some("2.0.0-abc"),
      resourceVersion = Some("1.9.9")
    ) shouldBe "2.0.0-abc"

    AppConfig.resolveAppVersion(
      configured = Some("@press.app-version@"),
      manifestVersion = None,
      resourceVersion = Some("1.9.9-xyz")
    ) shouldBe "1.9.9-xyz"

  test("resolveAppVersion falls back to dev when no version metadata is available"):
    AppConfig.resolveAppVersion(
      configured = None,
      manifestVersion = None,
      resourceVersion = None
    ) shouldBe "dev"

  test("AppConfig resolves non-empty version from classpath version.properties when placeholder is unexpanded"):
    val cfg = AppConfig(
      ConfigFactory
        .parseString("""press {
          http.host = "127.0.0.1"
          http.port = 8082
          jdbc.url = "jdbc:h2:mem:appconfig;DB_CLOSE_DELAY=-1"
          jdbc.user = "sa"
          jdbc.password = ""
          allow-registrations = false
          image-proxy-enabled = false
          demo-account-enabled = false
          app-version = "@press.app-version@"
        }""")
        .resolve()
    )
    cfg.appVersion should not be empty
    cfg.appVersion should not be "@press.app-version@"
    cfg.appVersion should not be "dev"

  test("generated Pekko reference.conf, version.conf, and version.properties are packaged on classpath"):
    Option(getClass.getResourceAsStream("/reference.conf")) shouldBe defined
    Option(getClass.getResourceAsStream("/version.conf")) shouldBe defined
    Option(getClass.getResourceAsStream("/version.properties")) shouldBe defined
    Option(getClass.getResourceAsStream("/public/assets/press-frontend.js")) shouldBe defined
    Option(getClass.getResourceAsStream("/public/assets/main.js.map")) shouldBe None

  test("resolveJdbcUrl derives H2 path from press.data-dir when default jdbc url is active"):
    val raw = ConfigFactory
      .parseString("""press {
        data-dir = "/app/data/"
        jdbc.url = "jdbc:h2:./data/press;COMPRESS=TRUE;WRITE_DELAY=10000;TRACE_LEVEL_FILE=0;CACHE_SIZE=65536"
      }""")
      .resolve()
    AppConfig.resolveJdbcUrl(raw) shouldBe
      "jdbc:h2:/app/data/press;COMPRESS=TRUE;WRITE_DELAY=10000;TRACE_LEVEL_FILE=0;CACHE_SIZE=65536"

  test("resolveJdbcUrl preserves explicit jdbc.url over press.data-dir"):
    val raw = ConfigFactory
      .parseString("""press {
        data-dir = "/app/data"
        jdbc.url = "jdbc:h2:/custom/press"
      }""")
      .resolve()
    AppConfig.resolveJdbcUrl(raw) shouldBe "jdbc:h2:/custom/press"

  test("MetricsConfig parses defaults and normalizes log format and bounds"):
    val cfg = MetricsConfig.fromSubConfig(
      ConfigFactory.parseString("""
        enabled = true
        log-interval = 3m
        log-format = "JSON"
        log-reset = false
        histogram-max-snapshots = 4
        jmx-enabled = true
      """)
    )
    cfg.enabled shouldBe true
    cfg.logInterval.toSeconds shouldBe 180L
    cfg.logFormat shouldBe "json"
    cfg.logReset shouldBe false
    cfg.histogramMaxSnapshots shouldBe 16
    cfg.jmxEnabled shouldBe true

  test("CacheConfig defaults unread-stats-ttl to 5m in code and application.conf"):
    val emptyDefaults = CacheConfig.fromSubConfig(ConfigFactory.empty())
    emptyDefaults.unreadStatsMax shouldBe 5000
    emptyDefaults.unreadStatsTtl.toMinutes shouldBe 5L

    val loaded = AppConfig(ConfigFactory.load())
    loaded.cache.unreadStatsMax shouldBe 5000
    loaded.cache.unreadStatsTtl.toMinutes shouldBe 5L
