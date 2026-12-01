package press.frontend

import japgolly.scalajs.react.ReactDOMClient
import org.scalajs.dom

object Main:
  def main(args: Array[String]): Unit =
    val _ = Theme.init()
    val el = dom.document.getElementById("root")
    val root = ReactDOMClient.createRoot(el)
    root.render(AppRoot.component())
