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
  onLogout: Callback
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
          ^.marginRight := "0.45rem",
          ^.onClick --> cb,
          if isActive then <.strong(label) else label
        )
      <.div(
        ^.display := "flex",
        ^.justifyContent := "space-between",
        ^.alignItems := "center",
        ^.padding := "0.35rem 0.5rem",
        ^.borderBottom := "1px solid #ddd",
        <.div(
          btn("Reader", p.active == View.Reader, p.goReader),
          btn("Subscriptions", p.active == View.Subscriptions, p.goSubscriptions),
          btn("Settings", p.active == View.Settings, p.goSettings),
          if p.showAdminLink then btn("Users", p.active == View.AdminUsers, p.goAdminUsers) else EmptyVdom
        ),
        <.button(^.onClick --> p.onLogout, "Logout")
      )
