package press.frontend.components

import japgolly.scalajs.react.Reusability
import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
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
  onShortcutsHelp: Option[Callback]
)

object LoggedInNav:
  given Reusability[LoggedInNavProps] = Reusability.always

  val component =
    ScalaFn
      .withHooks[LoggedInNavProps]
      .useState(())
      .render: ctx =>
      val p = ctx.props
      def btn(label: String, isActive: Boolean, cb: Callback) =
        <.button(
          ^.flexShrink := "0",
          ^.onClick --> cb,
          if isActive then <.strong(label) else label
        )
      <.div(
        ^.display := "flex",
        ^.alignItems := "center",
        ^.columnGap := "0.45rem",
        ^.flexWrap := "nowrap",
        ^.padding := "0.35rem 0.5rem",
        ^.borderBottom := "1px solid #ddd",
        ^.minWidth := "0",
        btn("Reader", p.active == View.Reader, p.goReader),
        btn("Subscriptions", p.active == View.Subscriptions, p.goSubscriptions),
        btn("Settings", p.active == View.Settings, p.goSettings),
        if p.showAdminLink then btn("Users", p.active == View.AdminUsers, p.goAdminUsers) else EmptyVdom,
        p.postSearch.fold[VdomNode](EmptyVdom):
          case (value, onChange) =>
            <.input(
              ^.`type` := "text",
              ^.placeholder := "Search posts (server)",
              ^.flex := "1 1 auto",
              ^.minWidth := "8rem",
              ^.value := value,
              ^.onChange ==> ((e: japgolly.scalajs.react.ReactEventFromInput) =>
                onChange(e.target.value)
              )
            )
        ,
        p.onShortcutsHelp.fold[VdomNode](EmptyVdom): onToggle =>
          <.button(
            ^.flexShrink := "0",
            ^.marginLeft := "auto",
            ^.fontSize := "0.8rem",
            ^.onClick --> onToggle,
            "Shortcuts (?)"
          )
        ,
        <.button(
          ^.flexShrink := "0",
          ^.marginLeft := (if p.onShortcutsHelp.isDefined then "0" else "auto"),
          ^.onClick --> p.onLogout,
          "Logout"
        )
      )
