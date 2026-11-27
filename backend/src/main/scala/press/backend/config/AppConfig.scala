package press.backend.config

import com.typesafe.config.Config

import java.util.Properties
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.FiniteDuration
import scala.util.Try
import scala.util.Using

final class RefreshConfig(
  val enabled: Boolean,
  val tickInterval: FiniteDuration,
  val minIntervalPerFeed: FiniteDuration,
  val perHostMinInterval: FiniteDuration,
  val parallelism: Int,
  val maxBackoffExponent: Int,
  val timestampPersistInterval: FiniteDuration = FiniteDuration(3600000L, TimeUnit.MILLISECONDS)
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
      maxBackoffExponent = 8,
      timestampPersistInterval = FiniteDuration(1, TimeUnit.HOURS)
    )

  def fromSubConfig(c: Config): RefreshConfig =
    new RefreshConfig(
      enabled = c.getBoolean("enabled"),
      tickInterval = finiteMs(c, "tick-interval", 60000L),
      minIntervalPerFeed = finiteMs(c, "min-interval-per-feed", 300000L),
      perHostMinInterval = finiteMs(c, "per-host-min-interval", 2000L),
      parallelism = if c.hasPath("parallelism") then c.getInt("parallelism") else 4,
      maxBackoffExponent =
        if c.hasPath("max-backoff-exponent") then c.getInt("max-backoff-exponent") else 8,
      timestampPersistInterval = finiteMs(c, "timestamp-persist-interval", 3600000L)
    )

final class CacheConfig(
  val enabled: Boolean,
  val entryContentMax: Int,
  val entryGuidMax: Int,
  val userSettingsMax: Int,
  val categoryTreeMax: Int,
  val authCacheMax: Int,
  val authCacheTtl: FiniteDuration,
  val unreadStatsMax: Int = 1000,
  val unreadStatsTtl: FiniteDuration = FiniteDuration(60000L, TimeUnit.MILLISECONDS)
)

object CacheConfig:
  private def finiteMs(c: Config, path: String, defaultMs: Long): FiniteDuration =
    val ms =
      if c.hasPath(path) then c.getDuration(path).toMillis
      else defaultMs
    FiniteDuration(ms, TimeUnit.MILLISECONDS)

  val disabled: CacheConfig =
    new CacheConfig(
      enabled = false,
      entryContentMax = 0,
      entryGuidMax = 0,
      userSettingsMax = 0,
      categoryTreeMax = 0,
      authCacheMax = 0,
      authCacheTtl = FiniteDuration(0, TimeUnit.MILLISECONDS),
      unreadStatsMax = 0,
      unreadStatsTtl = FiniteDuration(0, TimeUnit.MILLISECONDS)
    )

  def fromSubConfig(c: Config): CacheConfig =
    val catMax = if c.hasPath("category-tree-max") then c.getInt("category-tree-max") else 1000
    new CacheConfig(
      enabled = if c.hasPath("enabled") then c.getBoolean("enabled") else true,
      entryContentMax = if c.hasPath("entry-content-max") then c.getInt("entry-content-max") else 5000,
      entryGuidMax = if c.hasPath("entry-guid-max") then c.getInt("entry-guid-max") else 20000,
      userSettingsMax = if c.hasPath("user-settings-max") then c.getInt("user-settings-max") else 1000,
      categoryTreeMax = catMax,
      authCacheMax = if c.hasPath("auth-cache-max") then c.getInt("auth-cache-max") else 1000,
      authCacheTtl = finiteMs(c, "auth-cache-ttl", 300000L),
      unreadStatsMax = if c.hasPath("unread-stats-max") then c.getInt("unread-stats-max") else catMax,
      unreadStatsTtl = finiteMs(c, "unread-stats-ttl", 60000L)
    )

final class MetricsConfig(
  val enabled: Boolean,
  val logInterval: FiniteDuration,
  val logFormat: String,
  val logReset: Boolean,
  val histogramMaxSnapshots: Int,
  val jmxEnabled: Boolean
)

object MetricsConfig:
  private def finiteMs(c: Config, path: String, defaultMs: Long): FiniteDuration =
    val ms =
      if c.hasPath(path) then c.getDuration(path).toMillis
      else defaultMs
    FiniteDuration(math.max(0L, ms), TimeUnit.MILLISECONDS)

  val default: MetricsConfig =
    new MetricsConfig(
      enabled = true,
      logInterval = FiniteDuration(5, TimeUnit.MINUTES),
      logFormat = "logfmt",
      logReset = true,
      histogramMaxSnapshots = 128,
      jmxEnabled = false
    )

  val disabled: MetricsConfig =
    new MetricsConfig(
      enabled = false,
      logInterval = FiniteDuration(0, TimeUnit.MILLISECONDS),
      logFormat = "logfmt",
      logReset = true,
      histogramMaxSnapshots = 128,
      jmxEnabled = false
    )

  def fromSubConfig(c: Config): MetricsConfig =
    val rawFmt = if c.hasPath("log-format") then c.getString("log-format").trim.toLowerCase else "logfmt"
    val fmt = if rawFmt == "json" then "json" else "logfmt"
    val maxSnaps = if c.hasPath("histogram-max-snapshots") then math.max(16, c.getInt("histogram-max-snapshots")) else 128
    new MetricsConfig(
      enabled = if c.hasPath("enabled") then c.getBoolean("enabled") else true,
      logInterval = finiteMs(c, "log-interval", 300000L),
      logFormat = fmt,
      logReset = if c.hasPath("log-reset") then c.getBoolean("log-reset") else true,
      histogramMaxSnapshots = maxSnaps,
      jmxEnabled = if c.hasPath("jmx-enabled") then c.getBoolean("jmx-enabled") else false
    )

final class AppConfig(val raw: Config):
  def this() = this(com.typesafe.config.ConfigFactory.load())

  val httpHost: String = raw.getString("press.http.host")
  val httpPort: Int = raw.getInt("press.http.port")
  val jdbcUrl: String = AppConfig.resolveJdbcUrl(raw)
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
  val appVersion: String = AppConfig.resolveAppVersion(
    if raw.hasPath("press.app-version") then Some(raw.getString("press.app-version")) else None
  )
  val minimumPasswordLength: Int =
    if raw.hasPath("press.minimum-password-length") then raw.getInt("press.minimum-password-length") else 8
  val emailAddressRequired: Boolean =
    if raw.hasPath("press.email-address-required") then raw.getBoolean("press.email-address-required") else false
  val refresh: RefreshConfig =
    if raw.hasPath("press.refresh") then RefreshConfig.fromSubConfig(raw.getConfig("press.refresh"))
    else RefreshConfig.disabled

  val cache: CacheConfig =
    if raw.hasPath("press.cache") then CacheConfig.fromSubConfig(raw.getConfig("press.cache"))
    else CacheConfig.fromSubConfig(com.typesafe.config.ConfigFactory.empty())

  val metrics: MetricsConfig =
    if raw.hasPath("press.metrics") then MetricsConfig.fromSubConfig(raw.getConfig("press.metrics"))
    else MetricsConfig.disabled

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

object AppConfig:
  private val VersionPlaceholder = "@press.app-version@"
  private val DefaultJdbcUrl =
    "jdbc:h2:./data/press;COMPRESS=TRUE;WRITE_DELAY=10000;TRACE_LEVEL_FILE=0;CACHE_SIZE=65536"

  private[backend] def resolveJdbcUrl(raw: Config): String =
    val configuredUrl =
      if raw.hasPath("press.jdbc.url") then raw.getString("press.jdbc.url").trim
      else ""
    val dataDirOpt =
      if raw.hasPath("press.data-dir") then Option(raw.getString("press.data-dir")).map(_.trim).filter(_.nonEmpty)
      else None
    dataDirOpt match
      case Some(dir) if configuredUrl.isEmpty || configuredUrl == DefaultJdbcUrl =>
        val normalized = dir.stripSuffix("/")
        s"jdbc:h2:${normalized}/press;COMPRESS=TRUE;WRITE_DELAY=10000;TRACE_LEVEL_FILE=0;CACHE_SIZE=65536"
      case _ if configuredUrl.nonEmpty => configuredUrl
      case _ => DefaultJdbcUrl

  private[backend] def resolveAppVersion(
      configured: Option[String],
      manifestVersion: => Option[String] = Option(getClass.getPackage).flatMap(p => Option(p.getImplementationVersion)),
      resourceVersion: => Option[String] = readVersionProperty()
  ): String =
    configured
      .map(_.trim)
      .filter(v => v.nonEmpty && v != VersionPlaceholder)
      .orElse(manifestVersion.map(_.trim).filter(_.nonEmpty))
      .orElse(resourceVersion.map(_.trim).filter(_.nonEmpty))
      .getOrElse("dev")

  private def readVersionProperty(): Option[String] =
    Option(getClass.getResourceAsStream("/version.properties")).flatMap: stream =>
      Try(
        Using.resource(stream): in =>
          val props = new Properties()
          props.load(in)
          Option(props.getProperty("version")).map(_.trim).filter(_.nonEmpty)
      ).toOption.flatten

