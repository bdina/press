# Reader UI Polish QA Checklist

## Happy path
- Login and open reader page.
- Confirm subscription pane shows text rows with unread counts and feed icons.
- Select a subscription and verify listing shows title, feed name, and published time.
- Click listing row and click title text; both should open the same item in preview.
- In preview pane, use `Mark read` and `Mark unread` and verify state updates in listing.
- Click `Open original in new tab` and verify entry becomes read.
- Set dwell seconds to `3` and verify selected unread post marks read after ~3s.
- In `Unread` view, verify newly marked-read posts stay visible in light gray as you click other posts in the list, and are excluded only on refresh (list `Refresh` button, clicking active filter/feed, switching filters or feeds, `Refresh feed`/`Refresh all feeds`, or browser reload).
- Set preview max chars to `2000` and verify preview truncation.
- Toggle preview include images on/off and verify preview rendering changes.
- Use subscription search and post search and verify filtered results.
- Change order newest/oldest and verify listing reloads.
- Use selected subscription actions: mark all read, mark all unread, refresh selected feed.

## Failure path
- Save settings with dwell seconds `0`; expect inline validation error.
- Save settings with preview max chars `<100`; expect inline validation error.
- Force backend validation failure and verify server message is shown unchanged.
- Force mark read/unread request failure and verify non-blocking error appears.
- Force timer-based mark failure and verify non-blocking error appears.
- With no selected subscription, verify selected-feed actions are disabled and helper text is shown.

## Regression checks
- Existing auth flow still works for `/rest/user/settings`.
- Category and feed entries endpoints still return data with existing params.
- Migration from existing DB applies new settings columns and app starts cleanly.

## Responsive layout checks
- Resize browser from wide desktop to narrow/mobile width and verify panes reflow without horizontal clipping.
- Switch between landscape and portrait widths and confirm pane placement updates immediately.
- On wide screens, verify pane headers/actions stay on a single horizontal line.
- On narrow screens, verify controls wrap without overlap and remain clickable.
- Drag subscription and listing pane resizers, then resize browser; verify pane widths remain constrained and usable.
- Verify long feed names, entry titles, and meta text truncate with ellipsis instead of overflowing.

## Theme & appearance checks
- Open the app on a fresh browser session and verify the default mode is `System`, matching the operating system light/dark setting immediately on first paint without flash.
- Toggle the OS light/dark appearance while Press is open in `System` mode and verify the UI updates live without reload.
- Switch between `System`, `Light`, and `Dark` from both the top toolbar switcher and `Settings → Appearance` (as well as the sign-in screen).
- Reload the browser and verify the selected mode persists via `localStorage` (`press.theme.mode`) and synchronizes across open tabs.
- Verify NetNewsWire-inspired visual hierarchy in both Light and Dark modes: distinct sidebar surface, blue unread indicator dots, dimmed read titles, gold stars, focused/selected row contrast, readable article body typography, and styled scrollbars/form controls.
