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
