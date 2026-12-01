package press.frontend

import org.scalajs.dom
import scala.scalajs.js
import scala.util.Try

enum ThemePreference(val storageValue: String, val label: String):
  case System extends ThemePreference("system", "System")
  case Light extends ThemePreference("light", "Light")
  case Dark extends ThemePreference("dark", "Dark")

enum ResolvedTheme(val attrValue: String, val label: String):
  case Light extends ResolvedTheme("light", "Light")
  case Dark extends ResolvedTheme("dark", "Dark")

final case class ThemeDocumentState(
    dataTheme: Option[String],
    dataThemePreference: String,
    dataResolvedTheme: String
)

object Theme:
  val storageKey: String = "press.theme.mode"
  private val darkMediaQuery: String = "(prefers-color-scheme: dark)"

  val orderedPreferences: Vector[ThemePreference] =
    Vector(ThemePreference.System, ThemePreference.Light, ThemePreference.Dark)

  def parsePreference(raw: Option[String]): ThemePreference =
    raw.map(_.trim.toLowerCase) match
      case Some("light") => ThemePreference.Light
      case Some("dark") => ThemePreference.Dark
      case Some("system") => ThemePreference.System
      case _ => ThemePreference.System

  def resolve(preference: ThemePreference, systemPrefersDark: Boolean): ResolvedTheme =
    preference match
      case ThemePreference.Light => ResolvedTheme.Light
      case ThemePreference.Dark => ResolvedTheme.Dark
      case ThemePreference.System =>
        if systemPrefersDark then ResolvedTheme.Dark else ResolvedTheme.Light

  def dataThemeAttribute(preference: ThemePreference): Option[String] =
    preference match
      case ThemePreference.System => None
      case ThemePreference.Light => Some(ResolvedTheme.Light.attrValue)
      case ThemePreference.Dark => Some(ResolvedTheme.Dark.attrValue)

  def documentState(preference: ThemePreference, resolved: ResolvedTheme): ThemeDocumentState =
    ThemeDocumentState(
      dataTheme = dataThemeAttribute(preference),
      dataThemePreference = preference.storageValue,
      dataResolvedTheme = resolved.attrValue
    )

  def applyDocumentState(
      state: ThemeDocumentState,
      setAttribute: (String, String) => Unit,
      removeAttribute: String => Unit
  ): Unit =
    state.dataTheme match
      case Some(v) => setAttribute("data-theme", v)
      case None => removeAttribute("data-theme")
    setAttribute("data-theme-preference", state.dataThemePreference)
    setAttribute("data-resolved-theme", state.dataResolvedTheme)

  def description(preference: ThemePreference, resolved: ResolvedTheme): String =
    preference match
      case ThemePreference.System =>
        s"Matches your OS appearance (currently ${resolved.label})."
      case ThemePreference.Light =>
        "Always uses NetNewsWire Light appearance."
      case ThemePreference.Dark =>
        "Always uses NetNewsWire Dark appearance."

  def loadPreferenceFrom(getItem: String => Option[String]): ThemePreference =
    parsePreference(Try(getItem(storageKey)).toOption.flatten)

  def savePreferenceTo(setItem: (String, String) => Unit, preference: ThemePreference): Unit =
    val _ = Try(setItem(storageKey, preference.storageValue))

  def loadPreference(): ThemePreference =
    loadPreferenceFrom(k => Option(dom.window.localStorage).flatMap(ls => Option(ls.getItem(k))))

  def savePreference(preference: ThemePreference): Unit =
    savePreferenceTo(
      (k, v) => Option(dom.window.localStorage).foreach(_.setItem(k, v)),
      preference
    )

  def systemPrefersDark(): Boolean =
    Try:
      val w = dom.window.asInstanceOf[js.Dynamic]
      if js.isUndefined(w.matchMedia) then false
      else
        val mql = dom.window.matchMedia(darkMediaQuery)
        mql != null && mql.matches
    .getOrElse(false)

  def applyToDocument(preference: ThemePreference, resolved: ResolvedTheme): Unit =
    val state = documentState(preference, resolved)
    val _ = Try:
      Option(dom.document.documentElement).foreach: root =>
        applyDocumentState(
          state,
          (k, v) => root.setAttribute(k, v),
          k => root.removeAttribute(k)
        )
      dom.console.debug(
        s"[press:theme] preference=${preference.storageValue} resolved=${resolved.attrValue}"
      )

  def init(): (ThemePreference, Boolean) =
    val pref = loadPreference()
    val dark = systemPrefersDark()
    applyToDocument(pref, resolve(pref, dark))
    (pref, dark)

  def subscribeSystemChange(onChange: Boolean => Unit): () => Unit =
    Try:
      val w = dom.window.asInstanceOf[js.Dynamic]
      if js.isUndefined(w.matchMedia) then () => ()
      else
        val mql = dom.window.matchMedia(darkMediaQuery)
        val mqlDyn = mql.asInstanceOf[js.Dynamic]
        val listener: js.Function1[dom.Event, Unit] = (ev: dom.Event) =>
          val matches =
            Try(ev.asInstanceOf[js.Dynamic].matches.asInstanceOf[Boolean]).getOrElse(mql.matches)
          onChange(matches)
        if !js.isUndefined(mqlDyn.addEventListener) then
          mqlDyn.addEventListener("change", listener)
          () =>
            val _ = Try(mqlDyn.removeEventListener("change", listener))
        else if !js.isUndefined(mqlDyn.addListener) then
          mqlDyn.addListener(listener)
          () =>
            val _ = Try(mqlDyn.removeListener(listener))
        else () => ()
    .getOrElse(() => ())

  def subscribeStorageSync(onPreference: ThemePreference => Unit): () => Unit =
    Try:
      val listener: js.Function1[dom.StorageEvent, Unit] = (ev: dom.StorageEvent) =>
        if ev.key == null || ev.key == storageKey then
          onPreference(parsePreference(Option(ev.newValue)))
      dom.window.addEventListener("storage", listener)
      () =>
        val _ = Try(dom.window.removeEventListener("storage", listener))
    .getOrElse(() => ())
