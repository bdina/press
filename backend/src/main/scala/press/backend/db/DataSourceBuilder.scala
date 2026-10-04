package press.backend.db

import press.backend.config.AppConfig
import com.zaxxer.hikari.HikariDataSource
import javax.sql.DataSource

object DataSourceBuilder:
  def build(cfg: AppConfig): DataSource =
    val ds = new HikariDataSource()
    ds.setJdbcUrl(tuneH2Url(cfg.jdbcUrl))
    ds.setUsername(cfg.jdbcUser)
    ds.setPassword(cfg.jdbcPassword)
    ds.setMaximumPoolSize(8)
    ds

  private[backend] def tuneH2Url(url: String): String =
    val u = url.trim
    if u.startsWith("jdbc:h2:") && !u.contains(":mem:") then
      val opts = Seq(
        if !u.contains("COMPRESS=") then Some("COMPRESS=DEFLATE") else None,
        if !u.contains("WRITE_DELAY=") then Some("WRITE_DELAY=10000") else None,
        if !u.contains("TRACE_LEVEL_FILE=") then Some("TRACE_LEVEL_FILE=0") else None,
        if !u.contains("CACHE_SIZE=") then Some("CACHE_SIZE=65536") else None
      ).flatten
      if opts.isEmpty then u
      else
        val sep = if u.contains(";") then ";" else ";"
        u + sep + opts.mkString(";")
    else u
