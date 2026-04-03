package press.frontend

import org.scalajs.dom

enum View:
  case Login, Reader, Settings

object Router:
  def current(): View =
    val raw = Option(dom.window.location.hash).map(_.trim).filter(_.nonEmpty).getOrElse("#/login")
    parse(raw)

  def navigate(v: View): Unit =
    dom.window.location.hash = v match
      case View.Login => "#/login"
      case View.Reader => "#/reader"
      case View.Settings => "#/settings"

  private def parse(hash: String): View =
    if hash.startsWith("#/reader") then View.Reader
    else if hash.startsWith("#/settings") then View.Settings
    else View.Login
