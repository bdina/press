package press.frontend.components

import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import press.frontend.ResolvedTheme
import press.frontend.Theme
import press.frontend.ThemePreference

final case class ThemeSwitcherProps(
    preference: ThemePreference,
    resolved: ResolvedTheme,
    onSelect: ThemePreference => Callback,
    compact: Boolean = false
)

object ThemeSwitcher:
  val component =
    ScalaFn[ThemeSwitcherProps]: props =>
      val groupClass =
        if props.compact then "press-segmented press-segmented-compact"
        else "press-segmented"
      <.div(
        ^.className := groupClass,
        ^.role := "group",
        ^.aria.label := "Color theme",
        Theme.orderedPreferences.map { mode =>
          val active = props.preference == mode
          val btnClass =
            if active then "press-segmented-btn is-active"
            else "press-segmented-btn"
          val tooltip = mode match
            case ThemePreference.System =>
              s"Match system appearance (currently ${props.resolved.label})"
            case ThemePreference.Light => "NetNewsWire Light appearance"
            case ThemePreference.Dark => "NetNewsWire Dark appearance"
          <.button(
            ^.key := mode.storageValue,
            ^.`type` := "button",
            ^.className := btnClass,
            ^.title := tooltip,
            ^.aria.pressed := active,
            ^.onClick --> props.onSelect(mode),
            mode.label
          )
        }.toVdomArray
      )
