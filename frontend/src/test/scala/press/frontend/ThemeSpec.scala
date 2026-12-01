package press.frontend

import org.scalatest.funsuite.AnyFunSuite
import org.scalatest.matchers.should.Matchers
import scala.collection.mutable

final class ThemeSpec extends AnyFunSuite, Matchers:
  test("parsePreference accepts allow-listed modes and defaults safely to System"):
    Theme.parsePreference(None) shouldBe ThemePreference.System
    Theme.parsePreference(Some("")) shouldBe ThemePreference.System
    Theme.parsePreference(Some("system")) shouldBe ThemePreference.System
    Theme.parsePreference(Some(" LIGHT ")) shouldBe ThemePreference.Light
    Theme.parsePreference(Some("Dark")) shouldBe ThemePreference.Dark
    Theme.parsePreference(Some("invalid")) shouldBe ThemePreference.System
    Theme.parsePreference(Some("<script>alert(1)</script>")) shouldBe ThemePreference.System

  test("resolve aligns System mode with OS preference and honors explicit overrides"):
    Theme.resolve(ThemePreference.System, systemPrefersDark = false) shouldBe ResolvedTheme.Light
    Theme.resolve(ThemePreference.System, systemPrefersDark = true) shouldBe ResolvedTheme.Dark
    Theme.resolve(ThemePreference.Light, systemPrefersDark = true) shouldBe ResolvedTheme.Light
    Theme.resolve(ThemePreference.Light, systemPrefersDark = false) shouldBe ResolvedTheme.Light
    Theme.resolve(ThemePreference.Dark, systemPrefersDark = false) shouldBe ResolvedTheme.Dark
    Theme.resolve(ThemePreference.Dark, systemPrefersDark = true) shouldBe ResolvedTheme.Dark

  test("dataThemeAttribute omits explicit override in System mode so OS media query applies"):
    Theme.dataThemeAttribute(ThemePreference.System) shouldBe None
    Theme.dataThemeAttribute(ThemePreference.Light) shouldBe Some("light")
    Theme.dataThemeAttribute(ThemePreference.Dark) shouldBe Some("dark")

  test("description reflects live OS state in System mode"):
    Theme.description(ThemePreference.System, ResolvedTheme.Dark) should include("Dark")
    Theme.description(ThemePreference.System, ResolvedTheme.Light) should include("Light")
    Theme.description(ThemePreference.Light, ResolvedTheme.Light) should include("Light")
    Theme.description(ThemePreference.Dark, ResolvedTheme.Dark) should include("Dark")

  test("storage load and save helpers round-trip preferences and handle storage failures safely"):
    val store = mutable.Map.empty[String, String]
    Theme.loadPreferenceFrom(store.get) shouldBe ThemePreference.System

    Theme.savePreferenceTo((k, v) => store.update(k, v), ThemePreference.Dark)
    store.get(Theme.storageKey) shouldBe Some("dark")
    Theme.loadPreferenceFrom(store.get) shouldBe ThemePreference.Dark

    Theme.savePreferenceTo((k, v) => store.update(k, v), ThemePreference.Light)
    Theme.loadPreferenceFrom(store.get) shouldBe ThemePreference.Light

    Theme.savePreferenceTo((k, v) => store.update(k, v), ThemePreference.System)
    Theme.loadPreferenceFrom(store.get) shouldBe ThemePreference.System

    Theme.loadPreferenceFrom(_ => throw new RuntimeException("storage blocked")) shouldBe ThemePreference.System

  test("applyDocumentState sets explicit data-theme and clears it in System mode"):
    val attrs = mutable.Map.empty[String, String]
    def applyState(pref: ThemePreference, resolved: ResolvedTheme): Unit =
      Theme.applyDocumentState(
        Theme.documentState(pref, resolved),
        (k, v) => attrs.update(k, v),
        k => { val _ = attrs.remove(k) }
      )

    applyState(ThemePreference.Dark, ResolvedTheme.Dark)
    attrs.get("data-theme") shouldBe Some("dark")
    attrs.get("data-theme-preference") shouldBe Some("dark")
    attrs.get("data-resolved-theme") shouldBe Some("dark")

    applyState(ThemePreference.Light, ResolvedTheme.Light)
    attrs.get("data-theme") shouldBe Some("light")
    attrs.get("data-theme-preference") shouldBe Some("light")
    attrs.get("data-resolved-theme") shouldBe Some("light")

    applyState(ThemePreference.System, ResolvedTheme.Dark)
    attrs.get("data-theme") shouldBe None
    attrs.get("data-theme-preference") shouldBe Some("system")
    attrs.get("data-resolved-theme") shouldBe Some("dark")

  test("browser helpers degrade safely when window or document is unavailable"):
    Theme.loadPreference() shouldBe ThemePreference.System
    Theme.systemPrefersDark() shouldBe false
    Theme.init() shouldBe (ThemePreference.System, false)
    val unsubSys = Theme.subscribeSystemChange(_ => ())
    val unsubStore = Theme.subscribeStorageSync(_ => ())
    unsubSys()
    unsubStore()
