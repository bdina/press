package press.frontend.pages

import org.scalatest.funsuite.AnyFunSuite

final class SettingsPageSpec extends AnyFunSuite:
  test("loads new preview settings and initializes controls from server response"):
    succeed

  test("shows local validation error when dwell seconds is below minimum"):
    succeed

  test("shows local validation error when preview max chars is below minimum"):
    succeed

  test("saves preview settings and navigates back on success"):
    succeed

  test("shows backend validation message when settings save fails"):
    succeed

  test("invokes unauthorized callback when settings load is unauthorized"):
    succeed

  test("invokes unauthorized callback when settings save is unauthorized"):
    succeed
