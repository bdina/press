package press.frontend.components

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import press.frontend.ResolvedTheme
import press.frontend.ThemePreference
import press.frontend.View

final case class LoggedInNavProps(
  active: View,
  showAdminLink: Boolean,
  goReader: Callback,
  goSubscriptions: Callback,
  goSettings: Callback,
  goAdminUsers: Callback,
  onLogout: Callback,
  postSearch: Option[(String, String => Callback)],
  onShortcutsHelp: Option[Callback],
  themePreference: ThemePreference,
  resolvedTheme: ResolvedTheme,
  onSelectTheme: ThemePreference => Callback
)

object LoggedInNav:
  given Reusability[LoggedInNavProps] = Reusability.always

  val component =
    ScalaFn
      .withHooks[LoggedInNavProps]
      .useState(())
      .render: ctx =>
      val p = ctx.props
      def tabBtn(label: String, isActive: Boolean, cb: Callback) =
        <.button(
          ^.`type` := "button",
          ^.className := (if isActive then "press-toolbar-tab is-active" else "press-toolbar-tab"),
          ^.onClick --> cb,
          label
        )
      <.header(
        ^.className := "press-toolbar",
        <.span(^.className := "press-toolbar-brand", "PRESS"),
        <.nav(
          ^.className := "press-toolbar-nav",
          ^.aria.label := "Primary navigation",
          tabBtn("Reader", p.active == View.Reader, p.goReader),
          tabBtn("Subscriptions", p.active == View.Subscriptions, p.goSubscriptions),
          tabBtn("Settings", p.active == View.Settings, p.goSettings),
          if p.showAdminLink then tabBtn("Users", p.active == View.AdminUsers, p.goAdminUsers) else EmptyVdom
        ),
        p.postSearch.fold[VdomNode](<.span(^.className := "press-toolbar-spacer")):
          case (value, onChange) =>
            <.input(
              ^.`type` := "search",
              ^.className := "press-search-input press-toolbar-search",
              ^.placeholder := "Search posts (server)",
              ^.value := value,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                onChange(e.target.value)
              )
            )
        ,
        <.div(
          ^.className := "press-toolbar-right",
          ThemeSwitcher.component(
            ThemeSwitcherProps(
              preference = p.themePreference,
              resolved = p.resolvedTheme,
              onSelect = p.onSelectTheme,
              compact = true
            )
          ),
          p.onShortcutsHelp.fold[VdomNode](EmptyVdom): onToggle =>
            <.button(
              ^.`type` := "button",
              ^.className := "press-btn press-btn-sm press-btn-subtle",
              ^.title := "Keyboard shortcuts (?)",
              ^.onClick --> onToggle,
              "Shortcuts (?)"
            )
          ,
          <.button(
            ^.`type` := "button",
            ^.className := "press-btn press-btn-sm",
            ^.onClick --> p.onLogout,
            "Logout"
          )
        )
      )
