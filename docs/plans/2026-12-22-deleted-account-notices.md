# Plan: tell people about requests that go with a deleted account (2026-12-22)

## Why

Deleting an account (3af) also deletes its borrow requests, in both directions. The other person
isn't told: the owner may keep something aside for nobody, and the borrower waits for an answer
that can't come. Every other way a request ends already sends an email.

## Rules

- Only open requests (`REQUESTED`) are announced. Agreed loans block the deletion, and answered
  or returned ones need nothing from anyone.
- The existing request-email rules apply: an owner hears only if they were emailed about the
  request, nobody who turned these emails off or hasn't confirmed their address gets one, each
  person gets one email for all their requests, in their language.
- **What it says about the person who left:** their display name and the item, both of which the
  recipient already had on the Loans page, and that they are "no longer on Lendloop". Not the
  email address, the request's message or a suggestion to contact them.
- **Nothing is stored.** An in-app notice would have to keep the name of someone who asked to be
  erased, so the email is the only notice.
- The rows are gone after the commit, so the event carries the loaded requests instead of ids.
- Emails go out after the commit and in the background: a mail server that refuses or hangs
  can't undo the deletion or hold up the logout.
- Settings says, before the password, that the other person may be told.

## Acceptance criteria

1. Owner and borrower on an open request with the deleted account each get the right email.
2. No other personal data of the deleted user is in it.
3. A wrong password or a blocked deletion sends nothing; so do closed requests, requests between
   other people, and recipients the existing rules leave out.
4. A failing mail server: the account is deleted, the browser is logged out, other recipients
   still get theirs. A hanging one: the page answers anyway.
5. English and Czech, one and several requests.

## Out of scope

- Returned loans in owners' history under a placeholder name (needs a schema change).
- Retrying a failed email: the data to write it from no longer exists.
