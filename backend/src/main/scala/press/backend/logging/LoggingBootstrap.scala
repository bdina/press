package press.backend.logging

import com.typesafe.config.Config

object LoggingBootstrap:
  private val pathRoot = "press.logging.root-level"
  private val pathDir = "press.logging.log-directory"

  def install(raw: Config): Unit =
    val root =
      if raw.hasPath(pathRoot) then raw.getString(pathRoot).trim.toUpperCase else "INFO"
    val dir =
      if raw.hasPath(pathDir) then raw.getString(pathDir).trim else "logs"
    val _ = System.setProperty("PRESS_ROOT_LOG_LEVEL", if root.isEmpty then "INFO" else root)
    val _ = System.setProperty("PRESS_LOG_DIR", if dir.isEmpty then "logs" else dir)
