# Reader UI Polish QA Checklist

## Happy path
- Login and open reader page.
- Confirm subscription pane shows text rows with unread counts and feed icons.
- Select a subscription and verify listing shows title, feed name, and published time.
- Click listing row and click title text; both should open the same item in preview.
- In preview pane, use `Mark read` and `Mark unread` and verify state updates in listing.
- Click `Open original in new tab` and verify entry becomes read.
- Set dwell seconds to `3` and verify selected unread post marks read after ~3s.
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
