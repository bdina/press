package press.frontend

import org.scalajs.dom

enum View:
  case Login, Reader, Settings, Subscriptions, AdminUsers, ChangePassword

object Router:
  def current(): View =
    val raw = Option(dom.window.location.hash).map(_.trim).filter(_.nonEmpty).getOrElse("#/login")
    parse(raw)

  def navigate(v: View): Unit =
    dom.window.location.hash = v match
      case View.Login => "#/login"
      case View.Reader => "#/reader"
      case View.Settings => "#/settings"
      case View.Subscriptions => "#/subscriptions"
      case View.AdminUsers => "#/admin/users"
      case View.ChangePassword => "#/change-password"

  private def parse(hash: String): View =
    if hash.startsWith("#/reader") then View.Reader
    else if hash.startsWith("#/subscriptions") then View.Subscriptions
    else if hash.startsWith("#/admin/users") then View.AdminUsers
    else if hash.startsWith("#/settings") then View.Settings
    else if hash.startsWith("#/change-password") then View.ChangePassword
    else View.Login
