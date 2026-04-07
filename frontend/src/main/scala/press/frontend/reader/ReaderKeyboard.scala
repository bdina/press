package press.frontend.reader

import org.scalajs.dom

object ReaderKeyboard:

  def shouldIgnoreKeyboardShortcuts(target: dom.EventTarget): Boolean =
    target match
      case el: dom.html.Element =>
        val tag = el.tagName.toLowerCase
        tag == "input" || tag == "textarea" || tag == "select" || el.isContentEditable
      case _ => false

  def readerShortcutFromKeys(key: String, shift: Boolean, ctrl: Boolean, meta: Boolean, alt: Boolean): ReaderShortcutAction =
    if ctrl || meta || alt then ReaderShortcutAction.None
    else if shift && key.equalsIgnoreCase("a") then ReaderShortcutAction.MarkAllRead
    else if key == "?" || (shift && key == "/") then ReaderShortcutAction.ShowShortcutsHelp
    else if key == "h" || key == "H" then ReaderShortcutAction.ToggleSubscriptionSidebar
    else
      key match
        case "j" | "J" => ReaderShortcutAction.NextEntry
        case "k" | "K" => ReaderShortcutAction.PrevEntry
        case "m" | "M" => ReaderShortcutAction.ToggleRead
        case "s" | "S" => ReaderShortcutAction.Star
        case "v" | "V" => ReaderShortcutAction.OpenOriginal
        case _ => ReaderShortcutAction.None

  def shortcutFromKeyboardEvent(e: dom.KeyboardEvent): ReaderShortcutAction =
    if e.repeat || shouldIgnoreKeyboardShortcuts(e.target) then ReaderShortcutAction.None
    else readerShortcutFromKeys(e.key, e.shiftKey, e.ctrlKey, e.metaKey, e.altKey)
