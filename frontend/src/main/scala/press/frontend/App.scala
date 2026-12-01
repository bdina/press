package press.frontend

import japgolly.scalajs.react.callback.Callback
import japgolly.scalajs.react.component.ScalaFn
import japgolly.scalajs.react.vdom.html_<^.*
import org.scalajs.dom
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
import scala.scalajs.js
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
      .useState(Theme.loadPreference())
      .useState(Theme.systemPrefersDark())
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
          val _ = Theme.subscribeSystemChange: prefersDark =>
            ctx.hook6.setState(prefersDark).runNow()
          val _ = Theme.subscribeStorageSync: nextPref =>
            ctx.hook5.setState(nextPref).runNow()
        }
      }
      .useEffectWithDepsBy(ctx => (ctx.hook5.value.storageValue, ctx.hook6.value)) { ctx => _ =>
        Callback {
          val pref = ctx.hook5.value
          val sysDark = ctx.hook6.value
          Theme.applyToDocument(pref, Theme.resolve(pref, sysDark))
        }
      }
      .render: ctx =>
        val view = ctx.hook1.value
        val server = ctx.hook2.value
        val postKeywords = ctx.hook3.value
        val shortcutsHelpOpen = ctx.hook4.value
        val themePref = ctx.hook5.value
        val sysDark = ctx.hook6.value
        val resolvedTheme = Theme.resolve(themePref, sysDark)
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
        def selectTheme(next: ThemePreference): Callback =
          Callback {
            Theme.savePreference(next)
            Theme.applyToDocument(next, Theme.resolve(next, sysDark))
          } >> ctx.hook5.setState.value(next)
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
        def signInRequiredCard: VdomElement =
          <.div(
            ^.className := "press-auth-shell",
            <.div(
              ^.className := "press-auth-card",
              <.p(^.className := "press-auth-brand", "PRESS"),
              <.h2(^.className := "press-auth-title", "Sign in required"),
              <.p(^.className := "press-auth-subtitle", "Sign in to open your feeds and settings."),
              <.button(
                ^.`type` := "button",
                ^.className := "press-btn press-btn-primary",
                ^.onClick --> goLogin,
                "Go to login"
              )
            )
          )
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
                else None,
              themePreference = themePref,
              resolvedTheme = resolvedTheme,
              onSelectTheme = selectTheme
            )
          )
        <.div(
          ^.className := "press-app-shell",
          server.fold[TagMod](<.div(^.className := "press-loading-screen", "Loading…")): sv =>
            val treeReloadMs =
              sv.obj.get("treeReloadInterval").collect { case Num(n) => n.toLong }.getOrElse(0L)
            effectiveView match
              case View.Login =>
                LoginPage.component(
                  LoginProps(
                    initialSetupRequired = needSetup,
                    onDone = goReader,
                    themePreference = themePref,
                    resolvedTheme = resolvedTheme,
                    onSelectTheme = selectTheme
                  )
                )
              case View.ChangePassword =>
                Session.load() match
                  case None => signInRequiredCard
                  case Some(_) =>
                    ChangePasswordPage.component(
                      ChangePasswordProps(
                        onDone = afterPasswordChangeOk,
                        onUnauthorized = onLogout,
                        themePreference = themePref,
                        resolvedTheme = resolvedTheme,
                        onSelectTheme = selectTheme
                      )
                    )
              case View.Reader =>
                Session.load() match
                  case None => signInRequiredCard
                  case Some(_) =>
                    <.div(
                      ^.className := "press-reader-shell",
                      loggedInNav(View.Reader),
                      <.div(
                        ^.className := "press-reader-body",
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
                  case None => signInRequiredCard
                  case Some(_) =>
                    <.div(
                      loggedInNav(View.Subscriptions),
                      SubscriptionsPage.component(SubscriptionsProps(onUnauthorized = onLogout))
                    )
              case View.AdminUsers =>
                Session.load() match
                  case None => signInRequiredCard
                  case Some(_) =>
                    <.div(
                      loggedInNav(View.AdminUsers),
                      AdminUsersPage.component(AdminUsersProps(onUnauthorized = onLogout))
                    )
              case View.Settings =>
                Session.load() match
                  case None => signInRequiredCard
                  case Some(_) =>
                    <.div(
                      loggedInNav(View.Settings),
                      SettingsPage.component(
                        SettingsProps(
                          onBack = goReader,
                          onUnauthorized = onLogout,
                          themePreference = themePref,
                          resolvedTheme = resolvedTheme,
                          onSelectTheme = selectTheme
                        )
                      )
                    )
        )
