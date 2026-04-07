package press.frontend

import org.scalajs.dom

object Session:
  private val kUser = "press.user"
  private val kPass = "press.password"
  private val kApiKey = "press.apiKey"
  private val kAdmin = "press.admin"
  private val kPwdChange = "press.passwordChangeRequired"

  def loadApiKey(): Option[String] =
    Option(dom.window.localStorage.getItem(kApiKey)).map(_.trim).filter(_.nonEmpty)

  def saveApiKey(key: String): Unit =
    dom.window.localStorage.setItem(kApiKey, key.trim)

  def load(): Option[(String, String)] =
    for
      u <- Option(dom.window.localStorage.getItem(kUser)).map(_.trim).filter(_.nonEmpty)
      p <- Option(dom.window.localStorage.getItem(kPass))
    yield (u, p)

  def save(user: String, password: String): Unit =
    dom.window.localStorage.setItem(kUser, user)
    dom.window.localStorage.setItem(kPass, password)

  def saveAdmin(isAdmin: Boolean): Unit =
    dom.window.localStorage.setItem(kAdmin, if isAdmin then "1" else "0")

  def loadAdmin(): Boolean =
    Option(dom.window.localStorage.getItem(kAdmin)).contains("1")

  def savePasswordChangeRequired(required: Boolean): Unit =
    dom.window.localStorage.setItem(kPwdChange, if required then "1" else "0")

  def loadPasswordChangeRequired(): Boolean =
    Option(dom.window.localStorage.getItem(kPwdChange)).contains("1")

  def clear(): Unit =
    dom.window.localStorage.removeItem(kUser)
    dom.window.localStorage.removeItem(kPass)
    dom.window.localStorage.removeItem(kApiKey)
    dom.window.localStorage.removeItem(kAdmin)
    dom.window.localStorage.removeItem(kPwdChange)
