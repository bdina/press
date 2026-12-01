package press.frontend.components

import japgolly.scalajs.react.vdom.TagMod
import japgolly.scalajs.react.vdom.html_<^.*

object IndeterminateRefreshProgress:
  def when(visible: Boolean): TagMod =
    TagMod.when(visible)(
      <.progress(^.className := "press-progress")
    )
