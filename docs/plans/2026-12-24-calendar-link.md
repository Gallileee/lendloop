# Due dates in a calendar

Goal: people see when things are due where they already look, without opening Lendloop.

Acceptance criteria:
- Settings makes a secret link, `/calendar/{token}.ics`, that Google Calendar, Outlook and Apple Calendar can subscribe to.
- It lists the user's active loans in both directions, one all-day event each, in the language of their emails. A returned loan disappears.
- It works without a login. The token is 256 random bits; unknown, replaced and turned-off links are the same 404.
- The user can replace the link or turn it off. Both need a login and a CSRF token.
- Names typed by users can't add lines or events to the file.

Decisions:
- A subscription, not a file to download: a downloaded event would stay after the item came back.
- The token is stored as it is, so Settings can show the link again. It opens only data in the same database.
- The token is written with an update query and is read-only in the entity, so saving other settings at the same moment can't bring a replaced link back.
- No alarms in the events; reminders stay in the emails.
