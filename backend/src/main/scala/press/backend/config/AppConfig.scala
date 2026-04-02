package press.backend.config

import com.typesafe.config.Config

final class AppConfig(val raw: Config):
  def this() = this(com.typesafe.config.ConfigFactory.load())

  val httpHost: String = raw.getString("press.http.host")
  val httpPort: Int = raw.getInt("press.http.port")
  val jdbcUrl: String = raw.getString("press.jdbc.url")
  val jdbcUser: String = raw.getString("press.jdbc.user")
  val jdbcPassword: String = raw.getString("press.jdbc.password")
  val allowRegistrations: Boolean = raw.getBoolean("press.allow-registrations")
  val imageProxyEnabled: Boolean = raw.getBoolean("press.image-proxy-enabled")
  val demoAccountEnabled: Boolean = raw.getBoolean("press.demo-account-enabled")
  val appVersion: String = raw.getString("press.app-version")
  val minimumPasswordLength: Int =
    if raw.hasPath("press.minimum-password-length") then raw.getInt("press.minimum-password-length") else 8
  val emailAddressRequired: Boolean =
    if raw.hasPath("press.email-address-required") then raw.getBoolean("press.email-address-required") else false
