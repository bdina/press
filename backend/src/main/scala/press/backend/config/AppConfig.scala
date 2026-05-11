package press.backend.config

import com.typesafe.config.Config

import java.util.concurrent.TimeUnit
import scala.concurrent.duration.FiniteDuration

final class RefreshConfig(
  val enabled: Boolean,
  val tickInterval: FiniteDuration,
  val minIntervalPerFeed: FiniteDuration,
  val perHostMinInterval: FiniteDuration,
  val parallelism: Int,
  val maxBackoffExponent: Int
)

object RefreshConfig:
  private def finiteMs(c: Config, path: String, defaultMs: Long): FiniteDuration =
    val ms =
      if c.hasPath(path) then c.getDuration(path).toMillis
      else defaultMs
    FiniteDuration(ms, TimeUnit.MILLISECONDS)

  val disabled: RefreshConfig =
    new RefreshConfig(
      enabled = false,
      tickInterval = FiniteDuration(60, TimeUnit.SECONDS),
      minIntervalPerFeed = FiniteDuration(5, TimeUnit.MINUTES),
      perHostMinInterval = FiniteDuration(2, TimeUnit.SECONDS),
      parallelism = 4,
      maxBackoffExponent = 8
    )

  def fromSubConfig(c: Config): RefreshConfig =
    new RefreshConfig(
      enabled = c.getBoolean("enabled"),
      tickInterval = finiteMs(c, "tick-interval", 60000L),
      minIntervalPerFeed = finiteMs(c, "min-interval-per-feed", 300000L),
      perHostMinInterval = finiteMs(c, "per-host-min-interval", 2000L),
      parallelism = if c.hasPath("parallelism") then c.getInt("parallelism") else 4,
      maxBackoffExponent =
        if c.hasPath("max-backoff-exponent") then c.getInt("max-backoff-exponent") else 8
    )

final class AppConfig(val raw: Config):
  def this() = this(com.typesafe.config.ConfigFactory.load())

  val httpHost: String = raw.getString("press.http.host")
  val httpPort: Int = raw.getInt("press.http.port")
  val jdbcUrl: String = raw.getString("press.jdbc.url")
  val jdbcUser: String = raw.getString("press.jdbc.user")
  val jdbcPassword: String = raw.getString("press.jdbc.password")
  val allowRegistrations: Boolean = raw.getBoolean("press.allow-registrations")
  val maxFeedFetchBytes: Int =
    if raw.hasPath("press.fetch.max-feed-bytes") then raw.getInt("press.fetch.max-feed-bytes")
    else 5_242_880
  val imageProxyEnabled: Boolean = raw.getBoolean("press.image-proxy-enabled")
  val demoAccountEnabled: Boolean = raw.getBoolean("press.demo-account-enabled")
  val demoAccountName: Option[String] =
    if raw.hasPath("press.demo-account-name") then
      Option(raw.getString("press.demo-account-name")).map(_.trim).filter(_.nonEmpty)
    else None
  val appVersion: String = raw.getString("press.app-version")
  val minimumPasswordLength: Int =
    if raw.hasPath("press.minimum-password-length") then raw.getInt("press.minimum-password-length") else 8
  val emailAddressRequired: Boolean =
    if raw.hasPath("press.email-address-required") then raw.getBoolean("press.email-address-required") else false
  val refresh: RefreshConfig =
    if raw.hasPath("press.refresh") then RefreshConfig.fromSubConfig(raw.getConfig("press.refresh"))
    else RefreshConfig.disabled

  val treeReloadIntervalMs: Long =
    if raw.hasPath("press.ui.tree-reload-interval-ms") then raw.getLong("press.ui.tree-reload-interval-ms")
    else 60000L

  val loggingRequestEnabled: Boolean =
    if raw.hasPath("press.logging.request.enabled") then raw.getBoolean("press.logging.request.enabled")
    else true

  val loggingRequestLogClientErrors: Boolean =
    if raw.hasPath("press.logging.request.log-client-errors") then
      raw.getBoolean("press.logging.request.log-client-errors")
    else false
