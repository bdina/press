package press.frontend

import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
import scala.scalajs.js
import press.frontend.View
import press.frontend.components.LoggedInNav
import press.frontend.components.LoggedInNavProps
import press.frontend.pages.AdminUsersPage
import press.frontend.pages.AdminUsersProps
import press.frontend.pages.ChangePasswordPage
import press.frontend.pages.ChangePasswordProps
import press.frontend.pages.LoginPage
import press.frontend.pages.LoginProps
import press.frontend.pages.ReaderPage
import press.frontend.pages.ReaderProps
import press.frontend.pages.SettingsPage
import press.frontend.pages.SettingsProps
import press.frontend.pages.SubscriptionsPage
import press.frontend.pages.SubscriptionsProps
import scala.scalajs.concurrent.JSExecutionContext.Implicits.queue
import scala.util.Failure
import scala.util.Success
import ujson.*

object AppRoot:
  val component =
    ScalaFn
      .withHooks[Unit]
      .useState(Router.current())
      .useState(Option.empty[Value])
      .useState("")
      .useState(false)
      .useEffectOnMountBy { ctx =>
        Callback {
          ApiClient.getJson("/rest/server/get", None).onComplete:
            case Success(Right(v)) =>
              ctx.hook2.setState(Some(v)).runNow()
              val need = v.obj.get("initialSetupRequired").exists(_.bool)
              if need then
                Session.clear()
                ctx.hook1.setState(View.Login).runNow()
                Router.navigate(View.Login)
              else
                Session.load() match
                  case None =>
                    ctx.hook1.setState(Router.current()).runNow()
                  case Some(c) =>
                    ApiClient.getJson("/rest/user/profile", Some(c)).onComplete:
                      case Success(Right(pv)) =>
                        ApiClient.applyProfileResponse(pv)
                        if Session.loadPasswordChangeRequired() then
                          ctx.hook1.setState(View.ChangePassword).runNow()
                          Router.navigate(View.ChangePassword)
                        else
                          ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                            case Success(Right(_)) =>
                              val cur = Router.current()
                              if cur == View.Login then
                                ctx.hook1.setState(View.Reader).runNow()
                                Router.navigate(View.Reader)
                              else
                                ctx.hook1.setState(cur).runNow()
                            case Success(Left(_)) | Failure(_) =>
                              Session.clear()
                              ctx.hook1.setState(View.Login).runNow()
                              Router.navigate(View.Login)
                      case Success(Left(msg)) if ApiClient.isHttpUnauthorized(msg) =>
                        Session.clear()
                        ctx.hook1.setState(View.Login).runNow()
                        Router.navigate(View.Login)
                      case Success(Left(_)) | Failure(_) =>
                        Session.clear()
                        ctx.hook1.setState(View.Login).runNow()
                        Router.navigate(View.Login)
            case Success(Left(_)) | Failure(_) => ()
        }
      }
      .useEffectOnMountBy { ctx =>
        Callback {
          val onHashChange: js.Function1[dom.Event, Unit] =
            (_: dom.Event) => ctx.hook1.setState(Router.current()).runNow()
          dom.window.addEventListener("hashchange", onHashChange)
        }
      }
      .render: ctx =>
        val view = ctx.hook1.value
        val server = ctx.hook2.value
        val postKeywords = ctx.hook3.value
        val shortcutsHelpOpen = ctx.hook4.value
        val needSetup = server.flatMap(_.obj.get("initialSetupRequired")).exists(_.bool)
        val sessionPresent = Session.load().isDefined
        val effectiveView =
          if sessionPresent && Session.loadPasswordChangeRequired() && view != View.Login then
            View.ChangePassword
          else view
        def goLogin: Callback =
          ctx.hook1.setState(View.Login) >> Callback(Router.navigate(View.Login))
        def goReader: Callback =
          ctx.hook1.setState(View.Reader) >> Callback(Router.navigate(View.Reader))
        def goSettings: Callback =
          ctx.hook1.setState(View.Settings) >> Callback(Router.navigate(View.Settings))
        def goSubscriptions: Callback =
          ctx.hook1.setState(View.Subscriptions) >> Callback(Router.navigate(View.Subscriptions))
        def goAdminUsers: Callback =
          ctx.hook1.setState(View.AdminUsers) >> Callback(Router.navigate(View.AdminUsers))
        def onLogout: Callback = Callback(Session.clear()) >> goLogin
        def setPostKeywords(v: String): Callback = ctx.hook3.setState.value(v)
        def toggleShortcutsHelp: Callback =
          Callback {
            ctx.hook4.setState.value(!ctx.hook4.value).runNow()
          }
        def afterPasswordChangeOk: Callback =
          Session.load() match
            case None => goLogin
            case Some(c) =>
              Callback {
                ApiClient.getJson("/rest/user/settings", Some(c)).onComplete:
                  case Success(Right(_)) =>
                    ctx.hook1.setState(View.Reader).runNow()
                    Router.navigate(View.Reader)
                  case Success(Left(msg)) if ApiClient.isHttpUnauthorized(msg) =>
                    Session.clear()
                    ctx.hook1.setState(View.Login).runNow()
                    Router.navigate(View.Login)
                  case Success(Left(_)) | Failure(_) =>
                    Session.clear()
                    ctx.hook1.setState(View.Login).runNow()
                    Router.navigate(View.Login)
              }
        def loggedInNav(active: View): TagMod =
          LoggedInNav.component(
            LoggedInNavProps(
              active = active,
              showAdminLink = Session.loadAdmin(),
              goReader = goReader,
              goSubscriptions = goSubscriptions,
              goSettings = goSettings,
              goAdminUsers = goAdminUsers,
              onLogout = onLogout,
              postSearch =
                if active == View.Reader then Some((postKeywords, setPostKeywords))
                else None,
              onShortcutsHelp =
                if active == View.Reader then Some(toggleShortcutsHelp)
                else None
            )
          )
        <.div(
          ^.minHeight := "100vh",
          server.fold[TagMod](<.p("Loading…")): sv =>
            val treeReloadMs =
              sv.obj.get("treeReloadInterval").collect { case Num(n) => n.toLong }.getOrElse(0L)
            effectiveView match
            case View.Login =>
              LoginPage.component(LoginProps(needSetup, onDone = goReader))
            case View.ChangePassword =>
              Session.load() match
                case None =>
                  <.div(
                    <.p("Sign in required."),
                    <.button(^.onClick --> goLogin, "Go to login")
                  )
                case Some(_) =>
                  ChangePasswordPage.component(
                    ChangePasswordProps(onDone = afterPasswordChangeOk, onUnauthorized = onLogout)
                  )
            case View.Reader =>
              Session.load() match
                case None =>
                  <.div(
                    <.p("Sign in required."),
                    <.button(^.onClick --> goLogin, "Go to login")
                  )
                case Some(_) =>
                  <.div(
                    ^.height := "100vh",
                    ^.display := "flex",
                    ^.flexDirection := "column",
                    ^.overflow := "hidden",
                    loggedInNav(View.Reader),
                    <.div(
                      ^.flex := "1",
                      ^.minHeight := "0",
                      ReaderPage.component(
                        ReaderProps(
                          onLogout = onLogout,
                          treeReloadIntervalMs = treeReloadMs,
                          keywords = postKeywords,
                          shortcutsHelpOpen = shortcutsHelpOpen,
                          onToggleShortcutsHelp = toggleShortcutsHelp
                        )
                      )
                    )
                  )
            case View.Subscriptions =>
              Session.load() match
                case None =>
                  <.div(
                    <.p("Sign in required."),
                    <.button(^.onClick --> goLogin, "Go to login")
                  )
                case Some(_) =>
                  <.div(
                    loggedInNav(View.Subscriptions),
                    SubscriptionsPage.component(SubscriptionsProps(onUnauthorized = onLogout))
                  )
            case View.AdminUsers =>
              Session.load() match
                case None =>
                  <.div(
                    <.p("Sign in required."),
                    <.button(^.onClick --> goLogin, "Go to login")
                  )
                case Some(_) =>
                  <.div(
                    loggedInNav(View.AdminUsers),
                    AdminUsersPage.component(AdminUsersProps(onUnauthorized = onLogout))
                  )
            case View.Settings =>
              Session.load() match
                case None =>
                  <.div(
                    <.p("Sign in required."),
                    <.button(^.onClick --> goLogin, "Go to login")
                  )
                case Some(_) =>
                  <.div(
                    loggedInNav(View.Settings),
                    SettingsPage.component(
                      SettingsProps(
                        onBack = goReader,
                        onUnauthorized = onLogout
                      )
                    )
                  )
        )
