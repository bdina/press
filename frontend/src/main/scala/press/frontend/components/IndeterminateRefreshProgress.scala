package press.frontend.components

import japgolly.scalajs.react.vdom.TagMod
import japgolly.scalajs.react.vdom.html_<^.*

object IndeterminateRefreshProgress:
  def when(visible: Boolean): TagMod =
    TagMod.when(visible)(
      <.progress(
        ^.width := "100%",
        ^.height := "8px",
        ^.marginTop := "0.35rem",
        ^.display := "block"
      )
    )
