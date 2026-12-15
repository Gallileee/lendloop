# Plan: new borrow requests in one email a day (2026-12-15)

Why: PROGRESS next step 2. Every new request sends the owner its own email the moment it is made.
An owner with a popular shelf (a board-game collection in a big group) gets one email per request,
several a day. Lapses already come as one email per action (3ac); new requests are the last
one-email-each notice.

## Design

- A per-user choice, off by default so nothing changes for anyone who doesn't pick it:
  `app_user.request_digest boolean default false not null` (V20), `AppUser.requestDigest`.
- Settings: a second box under the request-emails box, "Send new requests to me in one email a day
  (in the evening) instead of one each". `SettingsForm.requestDigest` is a `Boolean` like
  `notifyRequests`: a page opened before the box existed leaves the stored value alone.
- `RequestEmails.send`: a `REQUESTED` event for an owner who chose the digest sends nothing and records
  nothing. The answer emails to the borrower are unchanged.
- `RequestDigestJob` (`@Scheduled`, `lendloop.request-digest.cron`, default `0 0 18 * * *`, `-` off,
  like the reminders): loads every open request (`REQUESTED`) whose owner chose the digest and wasn't
  emailed about it yet (`owner_emailed_at is null`), grouped by owner. Each owner who may be emailed
  (`mayBeEmailed(REQUESTS)`) gets one email: one request = the usual request email; two or more = a list
  with each borrower's message. Then `owner_emailed_at` is recorded for each listed request, so the
  next run doesn't repeat them and a later withdrawal or lapse emails the owner as before.
- A request withdrawn or answered before the evening is no longer `REQUESTED`, so it drops out of the
  digest and, because the owner was never emailed about it, its withdrawal sends nothing. That is
  the point: the owner hears only about what still needs an answer.
- A failed send is logged and not recorded, so the next run tries again (unlike an instant request
  email, a digest has no page waiting on it). One failed owner doesn't stop the others.
- An owner who turned request emails off gets nothing and nothing is recorded; if they turn them
  back on, the next digest lists the requests still open.

## Acceptance criteria

1. Owner with the digest off: unchanged (the existing RequestEmailTests stay green).
2. Owner with the digest on: asking sends no email; the job sends one email listing every open
   request with its borrower, item and message, English and Czech (Czech plural 2-4, 5+).
3. One open request: the usual request email, not a list of one.
4. A second run sends nothing; a request made after the first run comes in the next one alone.
5. A request withdrawn before the run is not listed and its withdrawal sends nothing; a withdrawal
   after the digest emails the owner as before.
6. Owners who turned request emails off or haven't confirmed their address get nothing; a failed send
   is retried on the next run and doesn't stop other owners.
7. Settings shows the box, saves it, and a form without the field leaves it alone.

## Out of scope

Choosing the hour, a digest for the borrower's answers, and per-group settings.
