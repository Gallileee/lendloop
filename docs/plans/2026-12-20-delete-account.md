# Plan: delete your own account (2026-12-20)

## Why

There is no way to leave Lendloop. Settings can change the password and the email address, and
unconfirmed, unused accounts are deleted by a job, but a confirmed user who wants out has to ask
whoever runs the server. GDPR Article 17 (right to erasure) expects this to be possible, and an
app holding names, emails and who-borrowed-what should offer it itself.

## Rules

- Settings gets a *Delete account* section at the bottom. It asks for the current password (an
  open session on someone else's screen isn't enough), and wrong guesses count like failed logins
  (`LoginThrottle`, as for the password change).
- Refused, with the reasons listed before any password is typed, while:
  - you own a group that has other members: hand it over or delete it first, so no group is left
    without an owner;
  - a loan between you and another account is still out (you lent something to someone on the
    app, or borrowed something): the thing still has to come back, and the other person's record
    of it would vanish. Loans to people outside the app are your own notes and don't block.
- The server checks the same rules again on the post (something may have changed meanwhile).
- Deleting removes: groups where you are the only member, your memberships, your things (and every
  loan or request about them), your requests and closed loans as a borrower, your tokens, the
  account. The database's `on delete cascade` foreign keys already cover everything but groups.
- Afterwards this browser is logged out and sent to the login page, which says the account was
  deleted; other sessions end on their next request (`SessionVersionFilter` ends sessions of
  accounts that no longer exist).

## Acceptance criteria

1. A user with no blockers types the password, the account and everything listed above is gone,
   another member's things and groups are untouched, and logging in again fails.
2. A wrong password deletes nothing and says so; five wrong ones pause it like failed logins.
3. Owning a group with other members, or an unreturned loan with another account, shows the
   reasons on Settings (no password field) and a post is refused; a loan to an outsider doesn't block.
4. English and Czech texts; the login page's "deleted" note in both.

## Out of scope

- Emailing people whose open request to you (or from you) disappears with the account.
- Keeping your returned loans in other owners' history under a placeholder name.
- A grace period / undo.

## Tasks

1. `AccountDeletionTests` (MockMvc, real sessions) for criteria 1-4: failing first.
2. Queries: `GroupMemberRepository.findOwnedGroupNamesWithOthers`, `findSoleOwnedGroupIds`;
   `LoanRepository.countActiveWithOtherAccounts`.
3. `AccountDeletionService` (blockers, delete), controller post, `SettingsPage` adds blockers.
4. `settings.html` section, messages (en, cs), `login.html` note.
5. `./mvnw verify`, mutation checks, browser check at 375/1440 px, README + PROGRESS.
