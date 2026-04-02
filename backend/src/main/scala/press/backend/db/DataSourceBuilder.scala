package press.backend.db

import press.backend.config.AppConfig
import com.zaxxer.hikari.HikariDataSource
import javax.sql.DataSource

object DataSourceBuilder:
  def build(cfg: AppConfig): DataSource =
    val ds = new HikariDataSource()
    ds.setJdbcUrl(cfg.jdbcUrl)
    ds.setUsername(cfg.jdbcUser)
    ds.setPassword(cfg.jdbcPassword)
    ds.setMaximumPoolSize(8)
    ds
