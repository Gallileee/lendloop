# Plan: loan history (2026-12-22)

Three changes, one commit each.

## 1. Owners keep returned loans when the borrower deletes their account

**Why:** a returned loan went with the borrower's account, so owners lost the history of their own things.

- V21 adds `loan.borrower_deleted` (false for every existing row) and loosens `ck_loan_one_borrower`: neither a user nor a name is allowed only for a returned loan with that flag and without a message.
- Before the account is deleted, its returned loans lose the user, the message, and the reminder and email times. Everything else it asked for or borrowed is deleted as before.
- The page says "a deleted account" / "smazaný účet". No date of deletion is stored: it would link one person's loans together.
- Log lines that name a loan no longer name the recipient's user id or email address.

Accepted when:
1. The owner still sees the loan; no column, page, email or new log line says whose it was.
2. Open, declined, withdrawn and lapsed requests, and loans of the leaver's own things, still go.
3. V21 keeps existing loans unchanged on H2 and PostgreSQL.
4. Settings says before the password what stays (English and Czech).

## 2. An item's loan history

**Why:** *Loans* lists the last 20 closed loans of everything together, without dates. Nothing answers "who had the drill, and did it come back on time?"

- `GET /items/{id}/history`: who, from when to when, and whether it came back on time or how many days late. Loans only, not requests nobody agreed to. Newest first, 20 per page.
- Only the item's owner; anyone else gets the same 404 as for an item that doesn't exist.
- Linked from *My things* and from the owner's lines in the *Loans* history.

Accepted when:
1. Changing the id in the URL to someone else's item, or logging out, shows nothing.
2. A page of 20 loans takes as many queries as a page of 1.
3. Odd page numbers (0, -1, 9999, text) don't cause an error page.
4. Late is counted in days after the due date, in the server's time zone; the due day itself is on time.

## 3. Build the image without downloading Maven

**Why:** the build stage ran `mvnw`, which downloads Maven every time; on 2026-12-20 that download failed and so did CI.

- The build stage uses the official Maven image, pinned by version and digest, with the version `mvnw` uses. Dependabot proposes updates.
- Measured: the *Build the image* step in CI, before and after.

Accepted when the image builds and passes the smoke test, and nothing in the build log downloads Maven itself.
