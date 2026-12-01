package press.frontend

import org.scalajs.dom
import scala.util.Try

object Session:
  private val kUser = "press.user"
  private val kPass = "press.password"
  private val kApiKey = "press.apiKey"
  private val kAdmin = "press.admin"
  private val kPwdChange = "press.passwordChangeRequired"

  private def getItem(key: String): Option[String] =
    Try(Option(dom.window.localStorage).flatMap(ls => Option(ls.getItem(key)))).toOption.flatten

  private def setItem(key: String, value: String): Unit =
    val _ = Try(Option(dom.window.localStorage).foreach(_.setItem(key, value)))

  private def removeItem(key: String): Unit =
    val _ = Try(Option(dom.window.localStorage).foreach(_.removeItem(key)))

  def loadApiKey(): Option[String] =
    getItem(kApiKey).map(_.trim).filter(_.nonEmpty)

  def saveApiKey(key: String): Unit =
    setItem(kApiKey, key.trim)

  def clearApiKey(): Unit =
    removeItem(kApiKey)

  def load(): Option[(String, String)] =
    for
      u <- getItem(kUser).map(_.trim).filter(_.nonEmpty)
      p <- getItem(kPass)
    yield (u, p)

  def save(user: String, password: String): Unit =
    setItem(kUser, user)
    setItem(kPass, password)

  def saveAdmin(isAdmin: Boolean): Unit =
    setItem(kAdmin, if isAdmin then "1" else "0")

  def loadAdmin(): Boolean =
    getItem(kAdmin).contains("1")

  def savePasswordChangeRequired(required: Boolean): Unit =
    setItem(kPwdChange, if required then "1" else "0")

  def loadPasswordChangeRequired(): Boolean =
    getItem(kPwdChange).contains("1")

  def clear(): Unit =
    removeItem(kUser)
    removeItem(kPass)
    removeItem(kApiKey)
    removeItem(kAdmin)
    removeItem(kPwdChange)
