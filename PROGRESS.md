# Progress log

## 2027-01-01: Milestone 3ar, a restart logs nobody out

Sessions are in the server's memory, so on the live instance every deploy logged everyone out and refused the form they were filling in. *Keep me logged in on this device* now lasts 30 days, and a form opened before a restart is saved after it. Plan and decisions: `docs/plans/2027-01-01-stay-logged-in.md`.

Found while reviewing it, each with a test that failed first:
- The CSRF cookie ended with the browser while the login didn't, so of several restored tabs only the last could send its form.
- *Log out* in a tab from before the last login answered with an error page and left the device remembered.
- Saving a name gave the browser a new key with the newest session version. On a lost phone, at the moment of *Log out everywhere else*, that would have undone it.

For tests: `csrf()` from spring-security-test replaces the app's token store with a session-based one for as long as the application context lives. `RememberedLoginTests` has its own context and reads the tokens from the pages.

Verified: `./mvnw test` on Java 17: 872 tests, 0 failures, 0 skipped (Docker was running). Nine mutants of the rules, cookies and keys: eight killed at first, the ninth (the replaced key's row stays behind) since an assertion was added. The jar in Edge at 375 and 1440 px: ticked by keyboard, two tabs with typed forms, the server stopped and started, both saved, log out; no overflow in English and Czech. The built image with PostgreSQL 18: remembered over `docker restart`.

Not done: a list of remembered devices. *Log out* in an old tab of a browser that isn't remembered still shows the error page, as before. Not verified: the live instance, which gets this with the next deploy; everyone has to log in once more then.

## 2026-12-30: live, and what the first person ran into

Lendloop runs at https://lendloop-3fxp.onrender.com (Render and Neon in Frankfurt, emails through Brevo on port 2525, all free). The first sign-up there found three things no test had:

- **"Log in" pressed twice ended on "Something went wrong"**, although the first press had logged in: it changed the CSRF token, so the second one was refused. `StaleFormHandler` takes whoever is logged in to their things. A form can't be sent twice within 10 seconds either (a script in the footer).
- **A form open while the server slept** was refused with the same page. It is still refused, but shown again with a sentence that nothing was sent. What was typed is gone.
- **The start took over three minutes.** The image is made with a cache of loaded and linked classes (AOT cache of Java 25), and uses only the fast compiler: 132 s to 51 s in a container with a tenth of a processor and PostgreSQL 18. With the default settings of the cache the app didn't start at all with 512 MB, so `AOTClassLinking` is off, and the smoke test on CI gives the app 512 MB too.

An idle app lets the database sleep now: no connections kept, waiting lists once an hour.

A free monitor asks for the icon every 5 minutes, so the app doesn't sleep while the database does. A whole loan between two people (sign-up, emails, invite, request, answer, return) was played in a browser on a local container of this version with PostgreSQL 18; on the live site only the sign-up and its email were tried.

## 2026-12-29: Milestone 3aq, nobody who asked is left in the dark

When an owner gives a thing or some days of it to one person, the others who asked are told and go on a waiting list by themselves, and anyone can wait for a thing or days that are taken. Plan and decisions: `docs/plans/2026-12-29-waiting-list.md`.

`return_watch` became `waiting` (V28), and existing entries go on waiting for "as soon as it's free". A request that can't be met closes with the new status `TAKEN` in the transaction that gave the thing away. Whatever frees days only publishes an event; `WaitingTurns` gives the turns after the commit, in the background, and looks through the lists every ten minutes and at every start.

The new PostgreSQL tests found two deadlocks before anyone else could. A request that slipped in between "lock the open loans" and "lock the item" was locked in the wrong order; now requests for an owner's things and whatever gives them away follow each other by the owner's row (4,500 random steps by six threads: 6 deadlocks in 1,800 steps before, none after). And deleting an account while its request was moved to the list deadlocked in 9 of 10 runs; the deletion now locks the account's open requests first.

An independent tester then found six more problems, all fixed with a test each:
- Someone the mail server refused stayed "about to get a turn", so nobody outside the line could ever ask. A failed email is now recorded, and whoever has one blocks nobody.
- Leaving a group during a request or an approval left an entry behind that blocked the thing and still showed it to the person. People are locked before their membership ends, and such an entry counts for nothing.
- Leaving while the owner lent the thing deadlocked, with an error page. One lock order for everything, and a page that says to try again if it ever happens.
- Requests for a thing that is no longer lent stayed open, and requests that were impossible before the upgrade did too.
- An approval with 299 other requests took 11 seconds, because each closed request flushed and read the whole line again. Now 0.2 s.
- A server that stopped between claiming and sending the email about a turn never sent it.

The second round (16,769 random actions through two instances, no overlap and no deadlock) found two small gaps, also fixed: a turn that ended while its email was being sent, and a request made at the moment a thing stops being lent.

Verified: `./mvnw verify` on Java 17: 849 tests, 0 failures, 0 skipped (Docker was running). Nine mutants of the line, turns, locks and emails all fail a test. The jar in demo mode with a scripted Edge at 375 and 1200 px in both languages: no overflow, no missing texts, no console errors; asking for taken days, waiting for them, and asking when it's the turn by keyboard, and the email about the turn in the log.

Not done: the length of a turn per thing, showing the place in line. Not verified: a server that really sleeps (Render); the tests set the times back instead.

## 2026-12-28: Milestone 3ap, reserving a thing for certain days

"Can I have the tent from 10 to 20 July?" A request can be for days, and the owner's yes makes it a reservation. Plan and decisions: `docs/plans/2026-12-28-reservations.md`.

A reservation is a `loan` row with the new status `RESERVED` (V27: `start_date`, `reserved_at`). Everything that takes an item for some days locks the item's row and asks `LoanService.whatTakes`. Locks go user, loan, item, always in this order. Declining, withdrawing and closing with a group now lock the loan too, because a reservation can be handed over at the same moment, and `Loan` writes every column.

An independent tester found eleven problems, all fixed with a test each: the exact time of a reservation stayed on the loan after its borrower deleted the account (now a check in V27 too), a thing reserved from today still took requests for now, "Handed over" was offered when it could only fail, deleting an item while a request was approved deadlocked on PostgreSQL. A random model of 5,000 steps and 50 seconds of eight threads on PostgreSQL found no day with two people; where two changes still wait for each other (once in thousands), the page says to try again.

Not done: reservations for people outside the app, a word to those whose days went to someone else, a waiting list.

## 2026-12-28: Compiled template expressions

`spring.thymeleaf.enable-spring-el-compiler=true`. The group page looks up `${item.name}` and the like by reflection for every item; Spring now compiles an expression after about 100 evaluations. The group page with 88 kB of HTML went from 8.7 to 5.8 ms (medians of 10 runs, alternating; faster in all 10). When a compiled expression meets an object it doesn't fit, Spring evaluates it the old way.

Checked by running the demo with the setting on and off and comparing 2100 pages of three users and a visitor, error pages included: the same HTML.

## 2026-12-28: The stylesheet is downloaded once

Its address now holds a hash of its content (`/css/app-<hash>.css`), and browsers may keep it for a year; before, Spring Security's `no-store` applied to it too. Eight pages in Edge: 8 downloads (35.1 kB) -> 1 (4.4 kB). A changed stylesheet gets a new address, and an address with another hash is a 404, so a browser never keeps the wrong file. Pages and photos keep the headers they had.

Spring's `ResourceUrlEncodingFilter`, the usual way, isn't used: it would look for a file behind every link of a page. The template asks for this one address.

Profiled, not changed. The start (10 s on a busy laptop) has no single big part: a third of the time is loading classes, 30% creating the repositories and checking their queries, 12% Hibernate, 7% Flyway. The group page with 200 items (23 ms) is 78% Thymeleaf, half of it evaluating expressions.

## 2026-12-27: Gzipped pages

`server.compression.enabled=true`. Found by measuring every page on a group of 30 people with 200 things: the pages take 6 to 15 queries however long the list is, but the group page was 290 kB of HTML, sent uncompressed. It is now 8.9 kB, My things (50 things) 47 kB -> 3.2 kB, the stylesheet 14.5 kB -> 3.9 kB. Server time stayed within the noise (group page: median 31.8 ms before, 31.3 ms after, 100 alternating requests).

Compressing a page that has both a secret and text from the address can leak the secret through the response size (BREACH). The CSRF token is masked anew in every response by Spring Security. The invite link on the owner's group page isn't; it was accepted because an attacker would have to watch the owner's traffic and make their browser open the page over and over, and the link expires in 7 days.

Not done then: the stylesheet was still fetched again on every page (see 2026-12-28).

## 2026-12-24: Milestone 3ao, "Does anyone have…?"

A member can ask a group for a thing nobody has listed, and whoever has one answers by adding it. Plan and decisions, including why asking emails nobody: `docs/plans/2026-12-24-does-anyone-have.md`.

The question's foreign key is to the membership, so leaving, removal, a deleted group and a deleted account need no code, and a question asked while its asker is leaving fails instead of staying behind. Answering locks the question, then saves the item and the answer in one transaction. Asking locks the account's row, for the limit and for double clicks.

Verified: `./mvnw verify` on Java 17, with 3an merged in: 690 tests, 0 failures, 0 skipped (Docker was running, so the overlapping cases ran on PostgreSQL). Eight mutants of the access checks, locks and the email filter all fail a test. The jar in demo mode with a scripted Edge: asking and answering by keyboard at 375 px, a 100-character title and a 300-character note without spaces, a wrong date, and the Czech page at 1440 px in dark mode: no overflow, no console errors, the email in the log.

Not done: answering with an item that is already listed.

## 2026-12-24: Milestone 3an, photos of items and search on My things

Every item can have a photo, and My things has a search with filters and pages. Plan and decisions: `docs/plans/2026-12-24-item-photos.md`.

**Uploads over the server's limit.** When Tomcat refuses a multipart request, the form's CSRF token is lost with the other fields, so the CSRF check answered 403 before anything could explain the size. `UploadLimitFilter` runs before it and sends the browser back to the form with the message.

**Memory.** In a container with 512 MB, uploads killed the app. `FileInputStream.readAllBytes` made the JVM take a buffer as large as the file outside the heap, which wasn't given back. Files are now read in small pieces, one photo at a time, and the image gives the heap a third of the memory instead of three quarters, which left too little for the JVM itself.

Also fixed: someone waiting for an item who turned off emails about requests still read "We'll tell you when it's back" on the group page. It now says that the emails are off, with a link to Settings.

Verified: `./mvnw verify` on Java 17, with 3am merged in: 666 tests, 0 failures, 0 skipped (Docker was running, so photos and the search also ran on PostgreSQL). The demo in the built image with 512 MB and one CPU: 24 uploads of a 24-megapixel, 10 MB photo sent at the same moment all succeeded, with about 400 MB used; before the changes above it was killed after about eight. Scripted Edge at 1440 and 375 px, English light and Czech dark: no overflow, no console errors. A photo with an EXIF orientation came out upright and without its metadata.

Not verified: a photo sent from an actual iPhone, and memory use on Render itself.

## 2026-12-24: Milestone 3am, more time on a loan, and "Tell me when it's back"

A borrower can propose a later return date and the owner accepts or declines it on *Loans*. A group member can ask to be emailed when a lent-out item is back. Plan and decisions: `docs/plans/2026-12-24-more-time-and-waiting.md`.

The proposal is three columns on `loan`, which a check (V24) allows only while the loan is `ACTIVE`; `original_due_date` keeps the first date for the history. So account deletion has nothing new to clear. V24 spells out `is not null` in the check, because a check that comes out as unknown passes.

This is the first locking of loan rows (`LoanRepository.findAndLock`). A save of `Loan` writes every column, so an accept that overlapped a return would have made the loan active again. The lock query has no joins, since PostgreSQL refuses `for update` on the empty side of a left join, and it has to be the first read of the loan in its transaction. Lock order: loan, then item (`ReturnWatches.watch`).

"Back" emails run after the commit on `applicationTaskExecutor`, one after another, and read the person, the item and the shared group again before each.

Verified: `./mvnw verify` on Java 17: 621 tests, 0 failures, 0 skipped (Docker was running, so the lock tests ran on PostgreSQL). 14 mutants of the locks, rules and emails: 13 killed at first; the check that an email is still current survived and has a test now. The packaged jar in demo mode with a scripted Edge at 1440 and 375 px, English and Czech: asking (by keyboard, with a 300-character note without spaces), extending, returning, the history and the group page; no overflow, no console errors, and the three emails in the log.

Not done: an email to the owner when a request for more time is withdrawn; holding the item for the first person waiting; a list of what I'm waiting for (it shows on the group page only).

## 2026-12-24: Milestone 3al, a demo to try without signing up

The `demo` profile (package `demo`) fills an in-memory H2 database with three flatmates, a group, twelve items and a loan in every status, dated from today, and puts a login button for each person on the login page. Plan and decisions: `docs/plans/2026-12-24-demo-profile.md`.

The accounts have a public password, so `DemoCheck` stops the start when `demo` meets `prod` or a database that isn't in memory. It runs before `ProductionCheck`; otherwise both profiles together would ask for a mail server instead of naming the demo.

Verified: `./mvnw verify` on Java 17: 588 tests, 0 failures, 0 skipped (Docker was running). The README's Maven command and the packaged jar were started in demo mode; the jar refuses `demo,prod` and a demo on an H2 file. `scripts/container-smoke.sh` passed against the built image, with new checks that a production database holds only the user who signed up, that `demo,prod` is refused and that the demo runs alone. Scripted Edge at 1440 and 375 px, English and Czech: the login button, My things, Loans and the group page, no overflow. Removing the profile from the seeder or the `prod` refusal from the check makes the tests fail.

Not done: search on My things and Loans, which only the group page has.

## 2026-12-24: Milestone 3ak, due dates in your calendar, Java 25, and the H2 bug from 3ah

**H2.** On a freshly migrated H2 database, no loan could be saved after about 30 minutes. H2 turns `status in (...)` in a check into a set that compares values with the connection that created the check (`ConditionInConstantSet`), and Hikari closes that connection after `max-lifetime`. V22 writes the two checks as `status = any (array[...])`, which keeps no connection. PostgreSQL stores both spellings the same way. V3, V6 and V19 stay as they are, since applied migrations can't change. New checks shouldn't use `in (...)`.

**Java.** Both Docker stages are on Java 25 LTS, pinned by digest, with Maven 3.10.2 in the image and in the wrapper. `java.version` stays 17, because that is the JDK on the development machine and nothing in the code needs more; CI runs the tests on 17 and 25. This covers what Dependabot's #56 and #57 ask for, except that #56 would build on Java 27, which isn't an LTS release.

**Calendar.** Settings makes a secret link to an iCalendar file with the user's active loans. Plan and decisions: `docs/plans/2026-12-24-calendar-link.md`.

Found on the way: since the book covers, the cards on *Loans* had the item's name squeezed beside the details, on a phone one or two letters per line ("Ca-ta-n"). The name is above them again.

Verified: `./mvnw verify` on Java 17: 577 tests, 0 failures, 0 skipped (Docker was running). The packaged jar with `max-lifetime=30000`: two loans saved 76 s after the start, no check errors in the log. Scripted Edge at 1440 and 375 px, English light and Czech dark: making, copying and turning off the link, no overflow. The image starts on Temurin 25.0.5.

An independent test of the pull request led to: *Log out everywhere else* turning the calendar link off (a password change does not, and Settings says so), events stamped with the time of the fetch so a renamed item updates, `X-Robots-Tag: noindex`, a component in an empty calendar, and long names without spaces wrapping on *Loans* and *My things*.

Not verified: a subscription in Google Calendar, Outlook or Apple Calendar, which needs a server on the internet.

## 2026-12-22: Milestone 3aj, the image build no longer downloads Maven

Why: the build stage ran `mvnw`, which downloads Maven from Maven Central every time. On 2026-12-20 that download failed (`wget: Failed to fetch apache-maven-...-bin.tar.gz`) and took the `container` job on `main` down with it, with nothing wrong in the code.

Design: the build stage starts from `maven:3.10.0-eclipse-temurin-17`, pinned by digest: the version the wrapper uses, on the same JDK. `mvnw` stays for local work and the `test` job, and is no longer copied into the build. Dependabot proposes new versions of the image; the wrapper has to be updated with it by hand.

Verified: the image builds locally (Docker) with no Maven download in the log; the `container` job runs the smoke test on it. Before, the *Build the image* step took 25 to 39 s (median 30 s, last 15 successful CI runs); the times after are in the pull request, since they can only be measured there.

Trade-offs and limits:
- This is about one download less that can fail, not about speed: the Maven image has to be pulled too.
- The app's dependencies still come from Maven Central on every build. Caching them would need a Docker layer cache in CI.

## 2026-12-22: Milestone 3ai, an item's loan history

Why: the *Loans* page lists the last 20 closed loans of everything together, without dates. Nothing answered "who had the drill, and did it come back on time?", which is what the kept loans of 3ah are for.

Design: `GET /items/{id}/history`, `LoanService.historyOf`. The item is looked up by id and owner, so someone else's id is the same 404 as a missing one. Two loan queries per page whatever its size: a count, and the loans with their borrowers in a left fetch join. The page number is clamped before the query, so 0, -1, 9999 or text show the nearest page. Newest first by `decided_at`, then id, so the order is stable between pages. Late is counted in days in the server's time zone (`Loan.daysLate`), as for "overdue". Plan: `docs/plans/2026-12-22-loan-history.md`.

Also: a long name without spaces made the *Loans* history wider than a phone screen; it wraps now.

Verified: `ItemHistoryTests` (13), and `historyOf` in `PostgresMigrationTest`. The packaged jar with 45 loans of one item and a scripted Edge: English light and Czech dark at 1440 and 375 px, paging, links from both pages, a 59-character name without spaces; no overflow, no console errors.

## 2026-12-22: Milestone 3ah, returned loans outlive the borrower's account

Why: next step 4. When a borrower deleted their account, the loans they had returned vanished from the owner's history (on delete cascade), so an owner lost the record of their own things.

Design: V21 adds `loan.borrower_deleted` and loosens `ck_loan_one_borrower`; the foreign key keeps its cascade. `LoanService.forgetBorrower` runs in the deleting transaction just before the delete and unlinks only `RETURNED` loans, so whatever it leaves goes with the account as before. It clears the user, the message, `last_reminder_on` and `owner_emailed_at`, and cuts the times of lending and returning to their day, which is all the history shows (`requested_at` can't be empty, so it repeats the day of lending). The day of the deletion isn't stored, because it would link one person's loans together. The check refuses a deleted borrower with a user, name or message; it leaves out the two email times, so that a reminder run that overlaps the deletion can't fail on it. `isOutsideApp()` now means "has a typed name", not "has no user". Plan: `docs/plans/2026-12-22-loan-history.md`.

Found on the way:
- Log lines about failed emails had the loan's id next to the recipient's user id, and mail errors repeat the address. They would still have said who a kept loan belonged to; now they say "the borrower" and only the kind of error (`Mailer.reason`).
- `POST /loans/{id}/cancel` on a loan without a user (someone outside the app) was a 500; now it's a 404.
- Approving a request in the same moment its borrower deleted their account could say "Lent" for a loan that was already gone, or end in a 500. Both now lock the borrower's `app_user` row first (`AppUserRepository.findAndLock`), and a loan that vanishes under a decline or a withdrawal gives a message instead of an error page.
- Not fixed: on a freshly migrated H2 database, saving a loan fails after about 30 minutes (Hikari's `max-lifetime`), because H2 evaluates `status in (...)` checks with the connection that created them. Reproduced with `max-lifetime=30000`. Local runs only; a restart helps.

An independent test of the pull request found four more things, all fixed with a failing test first: a reminder run already under way still emailed someone who had left and wrote into the anonymous row, exact times stayed in it, masking addresses in the log missed quoted ones, and the approval race above.

Verified: `DeletedBorrowerTests` (13), `DeletedBorrowerMigrationTest` on H2 and the same check in `PostgresMigrationTest` on PostgreSQL 17 (Docker). The packaged jar with a scripted Edge at 1440 and 375 px: borrow, return, delete the account, and the owner's Loans page says "to a deleted account"; no overflow, no console errors.

## 2026-12-22: Milestone 3ag, telling people about a deleted account's requests

Why: next step 4. Deleting an account (3af) silently took its open borrow requests off the other person's Loans page: an owner could keep a thing aside for nobody, and a borrower would wait for an answer that can't come.

Design: `DeletedAccountRequests` (loan package) is called by `AccountDeletionService` in the deleting transaction, just before the delete. It publishes one event with the open requests already loaded, because the rows are gone when the after-commit listener runs. `RequestEmails.sendDeleted` applies the rules of the other request emails (owner only if emailed about the request, emails on, address confirmed, one email per person). It runs on `applicationTaskExecutor` (`@EnableAsync` is new), unlike the other request emails: otherwise a mail server that hangs would keep the leaving person's page, and their logout, waiting for every recipient. What it says about them: their name and the item, which the recipient already saw, and "no longer on Lendloop"; not the address, not the request's message. No in-app notice, because it would have to store the name of someone who asked to be erased. Settings says before the password that the other person may get this email. No migration. Plan: `docs/plans/2026-12-22-deleted-account-notices.md`.

Done:
- `DeletedAccountRequests` (new), `RequestEmails`, `RequestEvent.Kind.DELETED_TO_*`, `ReminderMailer`, `AccountDeletionService`, `settings.html`, messages in English and Czech, README.
- Tests: `DeletedAccountEmailTests` (12), an account deletion in `PostgresMigrationTest`, the Settings text in `AccountDeletionTests`.

Verified:
- `./mvnw verify`: 527 tests, 0 failures, 0 skipped (Docker was running, so the PostgreSQL tests ran locally too).
- Mutation checks: 10 mutants, 8 killed at first. "Sent in the request thread" and "sent before the commit" survived; the hanging-server test was fixed and a rollback test added, and both are killed now.
- The packaged jar in memory with a scripted Edge and a fake SMTP server on localhost: Alex (English, owner) and Kim (Czech, borrower) got the right email after Sam deleted the account. With a mail server that accepts the connection and never answers, deleting took 174 ms and the browser was logged out. Settings at 375 and 1440 px: no horizontal overflow, no console errors.

Not verified: the emails in a real inbox.

Trade-offs and limits:
- A failed email isn't retried (the data to write it from is gone), and one still waiting when the app stops is lost.
- Someone who isn't emailed under the usual rules only sees the request gone.
- A request made in the same instant as the deletion can disappear unannounced.

## 2026-12-20: Milestone 3af, delete your own account

Why: the next steps were blocked or speculative (1: the live instance needs the owner's accounts; 2: only if owners use the daily email; 3: typo results next to real matches only after a check with real group data, which doesn't exist yet). Meanwhile a confirmed user had no way to leave: Settings could change the password and the email address, but deleting an account meant asking whoever runs the server. GDPR Article 17 (right to erasure) expects users to be able to do that themselves, and it has to be in place before a live instance.

Design: `AccountDeletionService` in the security package, next to the password change, with the same password check and `LoginThrottle` counting. Two blockers, because deleting would hurt someone else: a group you own with other members (`GroupMemberRepository.findOwnedGroupNamesWithOthers`; it would be left without an owner) and an `ACTIVE` loan with another account in either direction (`LoanRepository.countActiveWithOtherAccounts`, an inner join on the borrower, so loans to outsiders, the owner's own notes, don't count). `SettingsPage` adds the blockers, so Settings lists them instead of the form before anyone types a password (Postel, Doherty); the post checks them again inside the deleting transaction. Deleting removes the groups you are alone in (`findGroupIdsWhereAlone`), then `AppUserRepository.deleteAccount`; the existing `on delete cascade` keys take items, loans, memberships and tokens. The browser is logged out (`SecurityContextLogoutHandler`) and sent to `/login?deleted`; other sessions end on their next request because `SessionVersionFilter` already ends sessions of accounts that no longer exist. Only the user id is logged. Plan: `docs/plans/2026-12-20-delete-account.md`.

Done:
- `AccountDeletionService`, `DeleteAccountForm`, `AccountSecurityController` (`POST /settings/delete`), `SettingsPage`, three repository queries and `deleteAccount`, `settings.html` section (danger-zone card, own password input id), `login.html` note, messages in English and Czech (Czech plural 1 / 2-4 / 5+), README.
- Tests: `AccountDeletionTests` (9).

Verified:
- `./mvnw verify`: 514 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks (scratchpad script, committed first, each file restored from memory): 10/10 killed: blockers not checked on the post, a group you are alone in counted as a blocker, lent or borrowed loans not counted, outsider loans counted, wrong password not recorded, throttle not checked, groups you are alone in kept, every group treated as "alone", the session not logged out.
- Browser: the packaged jar in memory, playwright-cli driving Edge. Blocked (Czech, owner of a group someone joined through the invite link) at 1440 and 375 px; the form at both widths (44 px button, no horizontal overflow); a wrong password shows the error and doesn't keep the typed text; the right one lands on "Your account was deleted." and /settings then asks for a login. No console errors. Screenshots in `docs/screenshots/`.

Not verified: the cascade on PostgreSQL locally (CI runs the PostgreSQL tests; the foreign keys are the same migrations).

Trade-offs and limits:
- Nobody is emailed. An open request to or from the deleted user disappears from the other person's Loans page, and returned loans they borrowed disappear from owners' history. Keeping them under a placeholder name would need a nullable borrower with a "deleted account" label.
- No grace period or undo: the password and the "can't be undone" text are the guard, as for deleting a group.

## 2026-12-15: Milestone 3ae, new requests in one email a day

Why: next step 2. Every new borrow request emailed its owner the moment it was made, so an owner with a popular shelf got several emails a day. Lapses were already grouped (3ac); new requests were the last emails sent one per event.

Design: an opt-in per owner, off by default, so nobody's emails change until they choose it. `app_user.request_digest` (V20), a box under the request-emails box on Settings (`SettingsForm.requestDigest` is a `Boolean`, so a page opened before the box existed leaves the choice alone). `RequestEmails.send` skips a `REQUESTED` email when the owner chose the digest. `RequestDigestJob` (`lendloop.request-digest.cron`, `REQUEST_DIGEST_CRON`, default 18:00 server time, `-` off) loads the open requests whose owner chose it and wasn't emailed about them (`LoanRepository.findRequestsForDigest`, one fetch-join query), groups them by owner, and sends one email per owner: the usual request email for one request, otherwise `ReminderMailer.writeRequestDigest` ("2 new borrow requests" / "2 nové žádosti o půjčení", Czech `choice` for 2-4 and 5+, one line per request with its message). Each listed request gets `owner_emailed_at`, so the next run doesn't repeat it and a later withdrawal or lapse emails the owner as before. A request withdrawn or answered before the evening isn't open any more, so it isn't listed, and its withdrawal stays silent because the owner never heard of it. A failed send is logged and not recorded, so the next evening tries again; other owners still get theirs. Plan: `docs/plans/2026-12-15-request-digest.md`.

Done:
- `RequestDigestJob` (new), `RequestEmails`, `LoanRepository.findRequestsForDigest`, `ReminderMailer.writeRequestDigest`, `AppUser.requestDigest`, `SettingsForm` / `SettingsService`, `settings.html`, V20, messages (English and Czech), `application.properties`, `.env.example`, README.
- Tests: `RequestDigestTests` (11): nothing sent when asking; the evening list with messages; one request gets the usual email; Czech subjects for 2 and 5; no repeat on a second run, and a later request comes alone; a request withdrawn before the run is left out (its withdrawal silent); a withdrawal after the digest is emailed; owners who turned these off get nothing (and the request comes once they turn them on); a failed send is retried without stopping another owner; owners without the digest are unchanged; a failed instant email isn't picked up by the digest. `SettingsTests` +1.

Verified:
- `./mvnw verify`: 505 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks (scratchpad script, green baseline first, each file restored from memory): 10/10 killed. "Every owner digested" survived the first run; the test for a failed instant email was added and kills it.
- Browser: the packaged jar in memory, a scripted Edge run (Playwright) registers, ticks the box and saves. The box stays ticked after saving: English at 1440 px and 375 px, Czech at 375 px, no horizontal overflow, no console errors.

Not verified: the digest in a real inbox (the tests read the `MimeMessage` handed to the mail server); V20 on PostgreSQL locally (CI runs the PostgreSQL tests).

Trade-offs and limits:
- One hour for everyone (server time). The box says "each evening", which stays true only while the cron is in the evening.
- An owner who turns the digest off while requests are waiting isn't emailed about those; they are still on the Loans page.
- Answers to the borrower are still one email each: they come one at a time and need acting on less often.

## 2026-12-11: Browser checks, and what they found

Why: next step 1. The browser checks of the typo note, book covers, *Change email*, the unconfirmed-account cleanup and the lapse digest had waited for weeks, because the Browser pane would not start in unattended runs. This time a scratch Playwright script (not committed) drove Microsoft Edge against the packaged jar, run in memory with the arguments of the `lendloop-memory-demo` and `lendloop-cleanup-demo` launch configs. Every page was taken at 1440x900 and 375x812, light and dark (`emulateMedia`), with `Accept-Language: cs-CZ`. For each one the script checked the console, horizontal overflow, broken Czech (mojibake, unresolved `??key??` messages), duplicate ids, broken images and `<html lang>`.

Checked and fine:
- Typo note: Šárka searches "vrtacak" in a group that has Alex's "Vrtačka" and gets "Nic neodpovídá přesně „vrtacak“. Tyhle věci se píšou podobně." with only Vrtačka listed.
- Book covers: with covers on, "Duna" (ISBN 9780441013593) shows its Open Library cover (180x276) on the group page and on *My things*, in both sizes and both schemes. A member who hasn't turned covers on gets no `<img>` at all.
- *Change email*: the pending card, cancel ("cancelled" notice, the card is gone), a second request, the confirm page opened from the link in the log, and after confirming, Settings shows the new address. The log has the link sent to the new address and the notice sent to the old one. An invalid link gives the invalid-link page (404, on purpose).
- Lapse digest: Šárka asks for two of Alex's things and leaves the group. The log has ONE email to Alex, "2 žádosti o půjčení byly uzavřeny", listing both requests, with the owner's advice and the unsubscribe footer. Alex's *Loans* history shows both as "Uzavřeno: žádná společná skupina".
- Cleanup demo: an unconfirmed account got the warning email about 52 s after sign-up and was deleted about 102 s after it (cron every 10 s, warning at 45 s, deletion at 90 s).
- No horizontal overflow and no broken Czech on any page checked.

Found and fixed:
- Settings had two inputs with `id="currentPassword"` (the *Change email* form and the *Change password* form both use `th:field="*{currentPassword}"`). The email form's input now has its own id.
- No icon link, so browsers asked for `/favicon.ico`: a 404 in the console for logged-in users, and for anyone else a redirect to the login page. Now `favicon.svg` (public, like the stylesheet), linked from every page's head.
- Cards whose first or last element is a paragraph (the pending email change, *Email address*, *Other devices*) had 1em more space at that edge than at the other. Now `.card > :first-child` / `:last-child` drop that margin.
- On phones, your own free item in a group had an empty actions box that still added a 16 px gap below it. It is hidden when it has nothing in it.

Done:
- `settings.html`, `fragments.html`, `static/favicon.svg`, `SecurityConfig` (`/favicon.svg` public), `app.css`.
- Tests: `PageMarkupTests` (6): no duplicate ids on Settings (fresh, with a pending email change, and with the email form shown again with an error), the icon loads without a login, pages link it, the card and item-actions rules are in the stylesheet.

Verified:
- `./mvnw verify`: 493 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks (each file restored from a backup copy): 6/6 killed: the email password input without its own id, no icon link, the icon behind the login, and each of the three CSS rules removed.
- The same Playwright run on the fixed jar: no findings. The only console error left is the deliberate 404 of the invalid-link page.

Not verified: the icon in Safari and Firefox (only Edge was used); the CSS tests only check that the rules are in the stylesheet, and their effect was checked in the screenshots.

## 2026-12-11: Milestone 3ad, emails over an HTTP API

Why: next step 2. Render's free web services block outbound SMTP on ports 25, 465 and 587 since September 2025, and whether 2525 gets through is untested. 3ab left "a paid instance or an HTTP mail API (not built)" as the way out; without one, a free deployment could end up sending no sign-up confirmations or password resets at all.

Design: every email already goes through `Mailer.send(to, subject, text, unsubscribeUrl)`, so the new transport plugs in there and covers all of them (confirmation, password reset, email change, unconfirmed-account warning, reminders, owner notices, request emails, lapse emails and digests). `MAIL_TRANSPORT` (`lendloop.mail.transport`): `smtp` (default, unchanged) or `http`. With `http`, `ResendMailSender` (`@ConditionalOnProperty`) POSTs each email to Resend's `/emails` (https://resend.com/docs/api-reference/emails/send-email) with `Authorization: Bearer RESEND_API_KEY`: `from` (`MAIL_FROM` as it is), `to` (one address), `subject`, `text`, and `headers` with `List-Unsubscribe` / `List-Unsubscribe-Post` exactly as over SMTP, only on notifications. No `html`: the app sends only plain text. `RestClient` on the JDK client with 10-second connect and read timeouts, like the SMTP ones. A non-2xx answer, a timeout or no connection becomes a `MailSendException` (with the status and the provider's message, shortened, never the key), so every existing `catch (MailException e)` works unchanged. Resend over Brevo and Postmark: `MAIL_FROM` goes in as it is, headers are a plain object, a standard bearer token, and the free plan (3,000 emails a month, 100 a day) fits a friend-group library. `http` without a key, or an unknown transport value, stops the app at startup. `ProductionCheck`: `http` needs `RESEND_API_KEY` and no longer `SPRING_MAIL_HOST`. Plan: `docs/plans/2026-12-11-http-mail.md`.

Acceptance criteria: see the plan (six, from "default unchanged" to the docs).

Done:
- `ResendMailSender`, `Mailer` (picks it, validates the transport), `ProductionCheck` (transport + key), `application.properties` (`MAIL_TRANSPORT`, `RESEND_API_KEY`, `RESEND_BASE_URL`), `render.yaml`, `docs/DEPLOY.md` (both options in step 2), README, `.env.example`.
- Tests: `ResendMailSenderTest` (10), `HttpMailTransportTests` (3, the whole app against a local `com.sun.net.httpserver` fake of Resend, with an SMTP host set that nobody listens on), `MailerTest` (3), `ProductionCheckTest` 9 -> 13. No test calls Resend.

Verified:
- `./mvnw test`: 487 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks with a script (each file restored from a backup copy): 17/17 killed: Mailer ignoring the HTTP sender, any transport accepted, no `List-Unsubscribe`, no `List-Unsubscribe-Post`, no `Bearer`, error statuses not mapped (catch removed), network errors not mapped, no read timeout, empty `headers` sent, a blank key allowed, a 30-second timeout, long error pages not shortened; in `ProductionCheck`: no key needed for `http`, a mail host needed for `http`, an unknown transport accepted, an unset transport not treated as `smtp`, the transport property not read.

Not verified: a real email through Resend (needs the owner's account, API key and verified domain); that Gmail shows its unsubscribe button for mail sent this way (needs DKIM on the verified domain, which Resend sets up with the domain's DNS records).

Trade-offs and limits:
- One provider, not a pluggable list: another API means another small sender class.
- The free plan's 100 emails a day: a big reminder morning could hit it; the failures are logged and the reminders are retried on the next run, as with an SMTP failure.
- No `Idempotency-Key`: the app never retries a send by itself, so there is nothing to deduplicate.

## 2026-12-11: Milestone 3ac, one lapse email per person

Why: next step 3, the half the 3aa entry left open. Since 3aa each lapsed request sends its own email, so when Sam leaves a group with three requests to Alex, Alex gets three emails a second apart, and when a group is deleted the same person can get one as a borrower and another as an owner. That is noise about a single event (one leave), and it makes the actual news ("these are all off") harder to read than one list.

Design: `LapsedRequests` no longer publishes a `RequestEvent` per recipient and request. It collects the same `LAPSED_TO_OWNER` / `LAPSED_TO_BORROWER` events and publishes one `RequestsLapsed` per leave, removal or deletion (none when nothing closed). `RequestEmails.sendLapses` handles it after commit, in a new transaction as before: each request goes through the same checks as a single email (still `LAPSED`, the owner only if `wasOwnerEmailed()`, the recipient's `mayBeEmailed(REQUESTS)`; now one shared `recipient()` helper), what is left is grouped by recipient in the order the requests were closed, and each recipient gets one email. One request: exactly the 3aa email. Two or more: `ReminderMailer.writeLapseDigest`, subject "2 borrow requests were closed" / "2 žádosti o půjčení byly uzavřeny" (Czech `choice`: 2-4, 5+), a line per request ("- Sam's request for “Catan”", "- Your request to Alex for “Catan”"), then the advice for each role that appears. A mail failure is caught per recipient, so one bad address doesn't stop the others, and nothing undoes the leave. Plan: `docs/plans/2026-12-11-lapse-digest.md`.

Acceptance criteria:
- Several requests closed by one action: one email per person listing them all; a person in both roles (after a delete) gets one email with both kinds of line and both pieces of advice.
- Each request keeps the 3aa rules: the actor isn't told, the owner only about requests they were emailed about, nobody who turned these off.
- One request left after the checks: the 3aa email, unchanged.
- English and Czech, Czech plural for 2-4 and 5+.
- A mail server that is down doesn't undo the leave, and one failed recipient doesn't stop the next.

Done:
- `RequestsLapsed` (new event), `LapsedRequests` publishes it once, `RequestEmails.sendLapses` + `Lapse` + `recipient()`, `ReminderMailer.writeLapseDigest` / `sendLapseDigest`, `mail.lapsedDigest.*` (English and Czech).
- Tests: `LapseEmailTests` 9 -> 17. `deletingTheGroupEmailsOnlyThePeopleWhoDidntDeleteIt` now expects one email to Sam with both requests instead of two.

Verified:
- `./mvnw test`: 467 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks with a script (green baseline first, each file restored from a backup copy): 12/12 killed: always a digest (even for one request), never a digest, grouping by request instead of recipient, a mail failure stopping the other recipients, no "was the owner emailed" check, no opt-out check, the owner's or the borrower's advice always (one each), roles swapped in the lines, a fixed count in the subject, the digest event never published, the actor told as the owner.

Not verified: the digest in a real inbox (Mailpit). The tests read the `MimeMessage` the app hands to the mail server.

Trade-offs and limits:
- One email per action, not per day: someone who leaves two groups one after another can still cause two emails to the same person. A daily digest would merge those too, but would delay the news; next step 3.
- The lines are in the order the requests were made (loan id), not grouped by person.

## 2026-12-11: Milestone 3ab, ready to deploy

Why: next step 2. Nothing in the repo said how to run Lendloop anywhere but a laptop, and a deployment with a missing setting would still start: data in an H2 file the next redeploy wipes, sign-up confirmations only in the log, links in emails pointing at localhost, unsubscribe links that break on every restart. Behind a host's proxy, every user would also share the proxy's IP, so 30 failed logins from anyone would pause logins for everybody.

Design: a `prod` profile (the Dockerfile turns it on). `ProductionCheck` lists every missing setting and stops startup, so a deployment is fixed in one round. It is an `ApplicationListener<ApplicationEnvironmentPreparedEvent>` registered in `META-INF/spring.factories`, not a bean: the first CI run showed that as a `@Profile("prod")` bean it ran after the datasource and Flyway, so the H2 default was connected to (and in the container failed, as the non-root user can't create `/app/data`) before the check could speak. `application-prod.properties`: Tomcat's `native` forwarded headers (trusts `X-Forwarded-For` / `-Proto` only from private-network addresses, so a client can't fake its IP; `framework` would trust anyone), `Secure` session cookie, 10-second SMTP timeouts (emails are sent in the request thread and JavaMail waits forever by default), STARTTLS when offered. A multi-stage `Dockerfile` (JDK build, JRE run, non-root user, heap at 75 % of the container's memory). CI job `container` runs `scripts/container-smoke.sh`. `render.yaml` for a free Render web service; the database is Neon's free tier, because Render's free PostgreSQL is deleted after 30 days. Plan: `docs/plans/2026-12-11-deploy-ready.md`. Guide: `docs/DEPLOY.md`.

Acceptance criteria: see the plan (five, from "names every problem at once" to the guide).

Done:
- `ProductionCheck`, `application-prod.properties`, `Dockerfile`, `.dockerignore`, `scripts/container-smoke.sh`, CI job `container`, `render.yaml`, `docs/DEPLOY.md`, README *Deploy* section.
- Tests: `ProductionCheckTest` (9).

Verified:
- `./mvnw test`: 459 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- The real jar with `SPRING_PROFILES_ACTIVE=prod` and no settings: exit 1, all four problems listed, no Flyway or Hikari line in the log and no `data/` folder created.
- The image and the smoke test run only in CI (no Docker on the dev machine); see the PR's checks.

Not verified: a live deployment (needs the owner's Render, Neon and mail accounts); whether Render's free plan lets SMTP port 2525 through (it blocks 25, 465 and 587 since September 2025, https://render.com/changelog/free-web-services-will-no-longer-allow-outbound-traffic-to-smtp-ports); which addresses Render's proxy uses (DEPLOY.md step 4 checks it).

Trade-offs and limits:
- The free instance sleeps after 15 idle minutes, so the 08:00 reminder job can be skipped (DEPLOY.md).
- If SMTP is blocked on the free plan, emails need a paid instance or an HTTP mail API (not built).

## 2026-12-10: Milestone 3aa, lapsed requests by email

Why: next step 3 (first half). Since 3z a request closes when its two people stop sharing a group, but only the person who caused it saw that (in the confirmation). A borrower whose owner removed them, or an owner whose borrower left, learned it only by opening *History*. An owner emailed about a request could still be keeping the thing aside, and a borrower could be waiting for an answer that will never come. The same rule as 3y: news that ends an earlier email goes out in the same channel.

Design: `MembershipEndListener.membershipsEnded(userIds, actorId)`. `GroupService` passes who acted: the leaver, or the group owner who removed someone or deleted the group. For each lapsed request, `LapsedRequests` publishes a `RequestEvent` for each of the two people who isn't the actor: `LAPSED_TO_OWNER` or `LAPSED_TO_BORROWER`. The existing after-commit `RequestEmails` sends them. The owner's "only if they were emailed about the request" check, which was WITHDRAWN-only, became `Kind.followsUpOwnerEmail()` (WITHDRAWN, LAPSED_TO_OWNER). Emailing both people except the actor, rather than "everyone who isn't in `userIds`", also covers the removed member (they lost the membership but didn't cause it), and in a deleted group it emails everyone except the owner who deleted it. Plan: `docs/plans/2026-12-10-lapse-emails.md`.

Acceptance criteria:
- The borrower leaves: the owner hears "Sam's request for “Catan” was closed", only if they were emailed about the request.
- The owner removes the borrower: only the borrower hears "Your request for “Catan” was closed", with "ask Alex directly".
- A third member removes one of the two: both hear about it. The owner deletes the group: everyone else on a lapsed request hears about it, and the owner doesn't.
- No email when the two still share another group, or when the recipient turned these emails off. A mail server that is down doesn't undo the leave.
- English and Czech texts. Czech keeps names in brackets, in the nominative.

Done:
- `RequestEvent.Kind.LAPSED_TO_OWNER` / `LAPSED_TO_BORROWER` and `followsUpOwnerEmail()`; `ReminderMailer.writeRequestEmail` for both kinds; `mail.lapsedOwner.*`, `mail.lapsedBorrower.*` (English and Czech).
- `MembershipEndListener` and `GroupService` (leave, remove, delete) pass the actor; `LapsedRequests` publishes the events.
- Tests: `LapseEmailTests` (9).

Verified:
- `./mvnw test`: 450 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks with a script (each file restored afterwards), 7/7 killed: always emailing the owner or the borrower even when they acted (one each), never publishing to the borrower, no "was the owner emailed" check for lapses, a lapse email to the owner sent to the borrower, delete without an actor, remove with the removed member as the actor.

Not verified: the emails in a real inbox (Mailpit). The tests read the `MimeMessage` the app hands to the mail server.

Trade-offs and limits:
- A big group's deletion sends its lapse emails one after another in the request thread (README limitations).
- One email per lapsed request: someone with several requests to the leaver gets several emails. A digest (next step 3) would merge them.

## 2026-12-05: Milestone 3z, open requests close when people stop sharing a group

Why: a README limitation said "Removing a member, or leaving, doesn't withdraw their open borrow requests; the item's owner still sees and answers them." That is a hole in the app's one access rule: `LoanService.request` only lets you ask people you share a group with, but `approve` never checked it again, so an owner could lend through the app to someone who had left every group they shared, and a borrower kept waiting on a request for a thing they could no longer even see. OWASP's Authorization Cheat Sheet makes the point that permissions must hold for every step, not only the first one ("Validate the Permissions on Every Request", https://cheatsheetseries.owasp.org/cheatsheets/Authorization_Cheat_Sheet.html). The next steps' browser checks were not tried: the demo runs from the main clone, not this run's worktree.

Design: when the right goes away, close what depended on it, in the same transaction. `GroupService` (leave, remove, delete) calls a `group.MembershipEndListener` right after the memberships are deleted and flushed; `loan.LapsedRequests` implements it. The interface is defined in the group package and implemented in the loan package (dependency inversion), so groups don't depend on loans and the loan package's existing dependency on `GroupMemberRepository` stays the only link. A new status, `LAPSED` (V19 widens `ck_loan_status`), rather than reusing `CANCELLED`: *Cancelled* means "the borrower withdrew it", which is wrong when the owner left or the group was deleted.

Acceptance criteria:
- Leaving, being removed, or deleting the group closes every open request between two people who now share no group, in both directions; the old request can no longer be approved.
- Requests between people who still share another group stay open; agreed loans and already closed requests are untouched.
- The confirmation says how many were closed (English and Czech plurals), and says nothing extra when none were.
- The closed requests show in the Loans history as "Closed: no shared group" / "Uzavřeno: žádná společná skupina"; after rejoining, the same thing can be asked for again.

Done:
- `LoanStatus.LAPSED`, `Loan.lapse(now)` (only from REQUESTED, sets `decidedAt`, frees the open-request uniqueness key), `V19__loan_lapsed.sql`.
- `LoanRepository.findOpenRequestsInvolving(userIds)` (borrower or owner), `GroupMemberRepository.findUserIdsByGroupId`.
- `LapsedRequests` (`Propagation.MANDATORY`: only meaningful inside the transaction that deleted the memberships; one `shareAGroup` query per pair of people).
- `GroupService.removeMember` / `delete` return `Ended(name, closedRequests)`, `leave` returns the count; `GroupController.withClosedRequests` adds `group.flash.requestsClosed` (MessageFormat `choice`: Czech 1 / 2-4 / 5+).
- Found by the new tests: the Loans history listed a hard-coded set of closed statuses, so lapsed requests vanished from it. `LoanService.CLOSED` is now every status that isn't open.
- Tests: `LapsedRequestTests` (7), `LoanTest` +1 and LAPSED in the parameterised refusal cases.

Verified:
- `./mvnw test`: 441 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them, including V19 on PostgreSQL).
- Mutation checks with a script (green baseline first, files restored from a backup copy), 8/9 killed: never lapse, lapse even when a group is still shared, leave / remove / delete not calling the listener (one each), the flash never mentioning it, history without LAPSED, the query only looking at the borrower side. Equivalent: removing the explicit `members.flush()`, since Hibernate flushes pending deletes before a JPQL query on the same table anyway; kept so the listener doesn't depend on that.

Not verified: the Loans history and the flash in a browser (MockMvc checks the HTML).

Trade-offs and limits:
- Nobody is emailed about a lapsed request. An email to the person who didn't cause it ("Sam left Flat 4B, so their request for “Catan” was closed") would fit next to the withdrawal email; it's next step 3.
- No row locking between closing and approving at the same instant (see README limitations).

## 2026-12-01: Milestone 3y, the owner hears when a request is withdrawn

Why: next step 3 (second half). Since 3x the owner gets an email for every new request, but a borrower who withdrew it changed nothing in the owner's inbox: the last thing the owner read was "Sam would like to borrow “Catan”", so they might set it aside or answer for nobody, and only the Loans page showed otherwise. A notification that is followed by its cancellation should be cancelled in the same channel (the way a calendar sends a cancellation for an invitation it sent, RFC 5546 section 3.2.5 METHOD:CANCEL, https://www.rfc-editor.org/rfc/rfc5546#section-3.2.5).

Design: `RequestEvent.Kind.WITHDRAWN`, published by `LoanService.cancel`, handled by the same after-commit `RequestEmails` listener. The rule "only if they were emailed about it" needs a record, since whether the request email went out depends on things that change later (the owner's settings, a confirmed address, a mail server that was down). So V18 adds `loan.owner_emailed_at`, written by `RequestEmails` with an update query right after the request email was handed to the mail server. The Kind now carries the status the loan must still have (the `switch` became a field) and who gets the email (`toOwner()`).

Acceptance criteria:
- Withdrawing a request the owner was emailed about emails the owner, in their language: "Sam no longer needs “Catan”" / "Žádost zrušena: „Catan“ (Sam)".
- No email when the owner never got the request email: emails off at the time (even if turned on before the withdrawal), or the mail server failed.
- No email when the owner has turned these emails off since.
- Answering a request doesn't rewrite the record.

Done:
- `V18__request_owner_emailed.sql`: `loan.owner_emailed_at timestamp with time zone` (null for older loans, whose withdrawals stay silent as before).
- `Loan.ownerEmailedAt` mapped `insertable = false, updatable = false`, so saving the loan for a status change can't write it back to null; `LoanRepository.recordOwnerEmailed` (only that column, like `recordReminder`).
- `RequestEvent.Kind` with `status` and `toOwner()`; `RequestEmails` records the request email after a successful send and checks `wasOwnerEmailed()` for a withdrawal; `ReminderMailer.writeRequestEmail` writes it; `mail.withdrawn.*` in English and Czech.
- Tests: `RequestEmailTests` 11 -> 16 (the old "withdrawing sends nothing" became six cases: the email, Czech, emails off at request time, failed request email, turned off since, record kept after an answer).

Verified:
- `./mvnw test`: 430 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them, including V18 on PostgreSQL).
- Mutation checks on `RequestEmailTests` with a script (green baseline first), each restored afterwards, 7/7 killed: no owner-emailed check (2 failures), flag never recorded (2), flag recorded even when the send failed (1), no WITHDRAWN event (2), withdrawal sent to the borrower (3), withdrawal ignoring the opt-out (1), flag recorded for every kind (1; caught by comparing the time, as the tests run on the real clock).

Not verified: `updatable = false` on `ownerEmailedAt` only matters when a loan loaded before the request email finishes is saved after it (two requests at the same moment); no test races two requests.

Trade-offs and limits:
- The record is written in a second small transaction after the email: if the app stops between the two, the owner got the request email but won't get the withdrawal. Rare, and the Loans page is still right.
- A withdrawal that comes before the request email is recorded (the request page is still waiting for the mail server) finds no record and sends nothing.

## 2026-11-28: Milestone 3x, borrow requests and answers by email

Why: the README's first limitation was "Only due dates are emailed. New requests and answers are only visible in the app." So an owner who doesn't open Lendloop for a week never sees that a friend asked for the drill, and the friend waits without knowing. (The browser checks of next step 1 were tried first; starting `lendloop-memory-demo` was declined again in this automated run.)

Design: one more email list, `EmailList.REQUESTS`, with its own Settings box and its own signed one-click unsubscribe link, on by default like the others. `LoanService` publishes a `RequestEvent` (loan id + REQUESTED / APPROVED / DECLINED); `RequestEmails` is a `@TransactionalEventListener` (after commit), loads the loan in a new read-only transaction and writes the email with `ReminderMailer` (same greeting, Loans link and unsubscribe footer as the reminders). After commit, because sending inside the transaction would email about a request that is then rolled back (a lost race on V3's unique constraints), and a mail error would undo the request.

Acceptance criteria:
- A new request emails the owner, with the borrower's name, the item and the message (on one line); approving emails the borrower the return date; declining tells the borrower. In each recipient's language.
- Withdrawing a request, or a request the rules refuse, sends nothing.
- Nobody is emailed who turned these emails off (Settings or the link) or hasn't confirmed their address.
- A mail server that is down doesn't undo the request or show an error; it's logged.
- Turning these off leaves the other two lists alone, and a Settings page opened before the box existed (posting without it) doesn't turn them off.

Done:
- `V17__request_emails.sql`: `app_user.notify_requests` (default true, not null).
- `EmailList.REQUESTS`, `AppUser.notifyRequests` / `changeNotifyRequests`, `turnOff` / `wants`; `SettingsForm.notifyRequests` as a `Boolean` (null = keep), `SettingsService`, `settings.html` box.
- `RequestEvent`, `RequestEmails` (skips a loan whose status has changed since), `LoanService` publishes after `request`, `approve`, `decline`; `ReminderMailer.writeRequestEmail`.
- Texts in English and Czech (`mail.request.*`, `mail.approved.*`, `mail.declined.*`, `emailList.REQUESTS`, `settings.notifyRequests`); Czech subjects keep names in brackets in the nominative ("Žádost schválena: „Catan“ (Alex)").
- Tests: `RequestEmailTests` (11), `SettingsTests` +2 (off and on again, older page keeps it) and the new box on by default, `UnsubscribeTests` +1 (the REQUESTS link turns off only that list).

Verified:
- `./mvnw test`: 425 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them, including V17 on PostgreSQL).
- Mutation checks on `RequestEmailTests`, each restored afterwards: no event after a request (8 failures), a plain `@EventListener` instead of after commit (8: the new transaction can't see the uncommitted loan yet), no `mayBeEmailed` check (1), the message not put on one line (1). Equivalent: dropping the `catch (MailException)`, since Spring runs after-commit listeners in `afterCompletion`, which logs and swallows the exception anyway; the catch is kept for a clearer log line.

Not verified: the Settings box in a browser (the demo start was declined); its HTML is checked by MockMvc.

Trade-offs and limits:
- Sent in the request thread: the page waits for the mail server. `@Async` would hide that, but a lost email would then also be invisible to tests and logs tied to the request; for a friends' app the wait is small.
- Not retried; an outbox table would make it reliable, at the cost of a second job.
- Existing users get the new emails without being asked, like V5 did for the overdue notice; every email can be turned off in one click.
- Also removed a stale README limitation: emails have been in each user's language since V11.

## 2026-11-22: Milestone 3w, one typo forgiven in the group search

Why: next step 3. A search with a typo ("vrtacak", "herbrt") said "Nothing matches your search." although the thing was right there, and someone on a phone keyboard makes such typos all the time.

Research: Damerau, "A technique for computer detection and correction of spelling errors" (Communications of the ACM 7(3), 1964, https://doi.org/10.1145/363958.363994) found that over 80 % of misspellings are one insertion, deletion, substitution or swap of neighbours. Elasticsearch's `fuzziness: AUTO` (https://www.elastic.co/guide/en/elasticsearch/reference/current/common-options.html#fuzziness) allows no edit up to 2 letters, one for 3-5 and two from 6; here it is one edit from 5 letters, since "dune" or "cat" are one edit from too many other words.

Acceptance criteria:
- When the typed text finds nothing, things whose name (or description) has the same words with one edit per word of 5+ letters are shown, in order and next to each other as in the plain search, name matches first.
- A search that finds something is never given look-alikes ("drill" doesn't bring "Cordless dryll").
- Category and "free right now" still apply; shorter words must match the start of a word; two edits find nothing.
- The page says so: "Nothing matches “herbrt” exactly. These are spelled similarly." (Czech: "Nic neodpovídá přesně „herbrt“. Tyhle věci se píšou podobně.") instead of "Closest matches first."

Done:
- `group.TypoMatch`: `withinOneEdit` (Damerau / optimal string alignment distance <= 1 in one pass), `close` (one edit for words of 5+ letters without digits, or on the stems when the typed word has a Czech ending: "rtačky" -> "Vrtačka"; not for "vrták" vs "vrtačka", which are different things), `where` (the words as a phrase in the name or the description) and `similar` (name matches first, stable).
- `GroupService.page`: on an empty result with typed text, a second query with `ItemFilter.withoutText()` and `TypoMatch.similar`; `GroupPage.similar`.
- `groups/detail.html` note + `group.search.similar` in English and Czech.
- Tests: `TypoMatchTest` (30: 15 edit cases both ways, 10 typed-word cases, phrase and line rules, order, short searches, two edits), `GroupSearchTests` +3 (fallback with filters, exact match keeps look-alikes out, the note in both languages), one existing case changed on purpose (`rtačky` is now found as a typo, so the "stem must start a word" case uses `tačky`).

Verified:
- `./mvnw test`: 411 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks, each restored afterwards (all killed): no fallback (3 failures), fallback even after a match (12), no swap (6), stem route for words without an ending (1), 4-letter words corrected (4), fallback ignoring the other filters (1), words in any order (2).

Not verified: the page in a browser (starting `lendloop-memory-demo` was declined in this automated run); the note's HTML is checked by MockMvc in both languages.

Trade-offs and limits:
- Fallback only: a search that finds one thing won't also show the thing the person meant. Showing both would need a score to keep look-alikes below real matches (SearchRank tiers could take a "typo" tier), at the risk of flooding a short search.
- The fallback loads every lendable thing that passes the other filters and compares in Java: fine for tens of things per group, and only on a miss. A large group would want PostgreSQL's `pg_trgm` or `fuzzystrmatch`, which H2 doesn't have.
- No typo in the last word while it's still being typed ("vrtac" with a letter wrong), since a prefix with an edit matches too much.

## 2026-11-20: Milestone 3v, the deletion date in the banner

Why: next step 2. A warned account learned the deletion date only from the email, which may be the very email that never arrived (caught by a spam filter, or sent to a full inbox), while the page kept the mild "confirm to get loan reminders".

Acceptance criteria:
- Once an account is warned and would still be deleted (unconfirmed, no items, groups or loans as a borrower), every page's banner says when ("on 31 Oct 2026 or soon after", the same date as the email), in the warning colour, with the "Didn't get it?" link; Settings says it under the email address with what keeps the account.
- The date goes away on the next page view after the account is confirmed or gets an item, not only after the next cleanup run.
- Before the warning, and for confirmed accounts, nothing changes.

Done:
- `AppUserRepository.findWarnedAndUnused(id)`: warned and `UNUSED_AND_UNCONFIRMED`, checked live.
- `UnconfirmedAccountCleanup.deletionDateOf(userId)`; `deletionDate(createdAt, warnedAt)` is now shared by the email and the pages (later of sign-up + delete-after and warning + warning-period, the same conditions as `findUnusedToDelete`).
- `NavigationAdvice` `deletionDate` model attribute (GET, logged in); `fragments.html` banner text + `banner-warning` (alert background), `settings.html` alert; `banner.confirmEmail.deletion` and `settings.email.deletion` in English and Czech.
- Tests: `UnconfirmedAccountCleanupTests` +4 (banner and Settings in both languages after the warning and not before, the date equal to a late job's email, gone at once after an item or a confirmation, none for confirmed accounts).

Verified:
- `./mvnw test`: 378 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Mutation checks, each restored afterwards: without the unused conditions in `findWarnedAndUnused`, without the warning period in the date, and with the banner date never shown, `UnconfirmedAccountCleanupTests` fails each time.
- Demo (`lendloop-cleanup-demo`, packaged jar, 45 s / 90 s): a fresh unconfirmed account (registered and logged in with curl) showed the plain banner, and within a minute, after the job warned it, `/items` had `banner banner-warning` with "This account will be deleted on 20 Nov 2026 or soon after" and Czech Settings the alert with "20. 11. 2026". The pane was hidden, so this was checked on the HTML, not visually.

Trade-off: one more primary-key query per logged-in page view (only GETs), like the existing banner check.

## 2026-11-19: Milestone 3u, closest search matches first

Why: next step 4. Since the Czech word forms (3t), a search finds more, and the results were still in plain name order: searching "dune" listed "Children of Dune" before "Dune", and "vrtačka" could put "Sada vrtáků" (which mentions "do vrtačky" in its description) above the drill called just "Vrtačka".

Design: tiers, as in the "exact, then prefix, then contains" ordering most site searches use, and in line with Dolamic & Savoy's point (see 3t) that stems are a recall aid: a stem-only match ranks below a match of the typed text in the name. No scores to tune.

Acceptance criteria:
- With typed text, results come in this order: the exact name or the book's ISBN; a name starting with the typed words; the words elsewhere in the name; part of a word in the name; another Czech word form in the name; the words in the description; anything else (part of a word or a word form in the description).
- Within a tier, the old order (name ignoring case, then id).
- A category or "free right now" without text keeps the plain name order; what matches doesn't change, only the order.
- The page says "Closest matches first." (Czech: "Nejbližší shody jsou nahoře.") when text was typed and more than one thing matches.

Done:
- `group.SearchRank`: `Tier` enum, `tier(item, filter)` on the stored `search_text` / `search_stems` (first line = name, second = description) and `hasWholeWords` (no letter or digit on either side), `bestFirst` = a stable `List.sort` by tier. `GroupService.page` copies the query result into an `ArrayList` and ranks it.
- `groups/detail.html` + `group.search.bestFirst` in English and Czech.
- Tests: `SearchRankTest` (20: 16 tier cases, ISBN, word boundaries, stable order, no text), `GroupSearchTests` +3 (closest first in Czech and English, filters alone keep name order, the note), and one existing expectation changed on purpose ("dune" with "free right now" off now lists "Dune" first).

Verified:
- `./mvnw test`: 374 tests, 0 failures, 7 skipped (PostgreSQL / Docker; CI runs them).
- Browser (`lendloop-memory-demo`, Czech, dark mode): with "Vrtačka", "Aku vrtačka", "Příklepová vrtačka" and "Sada vrtáků" ("Hodí se do vrtačky"), "vrtačka" lists them in that order and "vrtačky" lists Aku, Příklepová, Vrtačka, Sada; the note shows above the list and the count says "4 z 4". This also covers the Czech word forms part of next step 1.
- Mutation checks, each restored afterwards: without the `bestFirst` call, 2 `GroupSearchTests` fail; with the name-start tier not checking the word end, 3 `SearchRankTest` cases fail; without the left word boundary, 1 fails.

Trade-offs and limits:
- Ranking happens in Java on the unpaged result (tens of things per group). If the group page is ever paged, the tiers must move into SQL (`order by case ... end`), or each page would be ranked on its own.
- No typo tolerance and no weighting by how many words match; a multi-word search is still one phrase.

## 2026-11-17: Milestone 3t, Czech word forms in search

Why: next step 4. Czech nouns and adjectives change their endings with the case, so someone looking for a drill types "vrtačky" (have you got any drills?) or "vrtačku", and the substring search only found "vrtačka" when typed in that form.

Research: Dolamic & Savoy, "Indexing and stemming approaches for the Czech language" (Information Processing & Management 45(6), 2009, https://ir.webis.de/anthology/2009.ipm_journal-ir0anthology0volumeA45A6.6/) found that ignoring word forms costs Czech search a lot, and that a *light* stemmer (case endings only) does about as well as an aggressive one; Snowball's Czech stemmer (https://snowballstem.org/algorithms/czech/stemmer.html) also starts from the light version and notes the aggressive one overstems. PostgreSQL full-text search has no Czech dictionary built in and wouldn't run on H2 in the tests.

Acceptance criteria:
- "vrtačky", "vrtačkou", "vrtacce" find "Vrtačka"; "knize" finds "Kniha"; "žebříky" finds "Žebřík"; "Petr" finds "Petrova".
- The words still have to be in order, start a word, and stay within the name or within the description (as the plain search).
- Stemming only adds matches: everything the old search found is still found.
- Existing items get their stems from a migration; creating and editing keep them in step.

Done:
- `CzechStemmer` (item package): the paper's light stemmer on folded words (lower case, no accents, as `SearchText` leaves them): the longest case ending that leaves enough of the word, possessive `-ov`/`-in`/`-uv`, then the sound changes (k/c, h/z, čt/ck, the "e" before the last letter). Left out because folding blurs them: "št" -> "sk" and "ů" -> "o". Words under 4 letters and words with digits stay as they are.
- `SearchText.stems` / `stemsForItem`: each word after a space (`" priklp vrtack\n bosch s kufrik"`), a newline between the name and the description.
- `item.search_stems` (not null, 2502 characters: never longer than `search_text` + 2), filled by the **Java migration `V16__item_search_stems`** (batches of 500, then `not null`), kept in step by `Item.update`.
- The group search matches `search_text like '%text%'` **or** `search_stems like '% stem1 stem2%'` (`ItemFilter.stemsPattern()`, escaped like `likePattern()`). The first stem has to start a word and match the whole stem, the last may be cut short, so "příklepové vrt" still finds "Příklepová vrtačka" while it's being typed.
- Tests: `CzechStemmerTest` (18: word forms of seven words, short words, digits, ending lengths, words kept apart), `SearchTextTest` +3, `ItemFilterTest` +4, `GroupSearchTests` +3, `SearchStemsMigrationTest` (1, Flyway to V15, items, then V16), `PostgresMigrationTest` +1 query (CI only). 351 in total locally, 0 failures, 7 skipped (PostgreSQL / Docker).

Verified:
- `./mvnw test`: 351 tests, 0 failures, 7 skipped.
- Mutation checks: with the stems branch left out of the query, 2 `GroupSearchTests` fail; without the k/c rule, 2 `CzechStemmerTest` cases and `otherCzechWordFormsFindTheThing` fail. Restored afterwards.

Not verified: the search in a browser (starting `lendloop-memory-demo` was declined in this automated run), and PostgreSQL locally (CI runs it).

Trade-offs and limits:
- A rule-based light stemmer, not a dictionary: irregular forms ("pes" / "psa", "člověk" / "lidé") stay apart, and a few unrelated words may meet ("noha" and "nože" both become "noh"). It also cuts English words ("game" -> "gam"), which only matters for which words end up equal, since both sides are cut alike.
- Like V12, the migration calls the app's stemmer; a later change to the rules needs its own re-fill migration.

## 2026-11-14: Milestone 3s, delete unused unconfirmed accounts

Why: next step 3. Signing up with a typo, or with someone else's address, made that address taken for good: the real owner couldn't sign up with it, and nothing ever cleaned it up. Keeping data nobody uses also goes against the storage-limitation principle (GDPR Art. 5(1)(e), https://gdpr-info.eu/art-5-gdpr/).

Design: only accounts that are unconfirmed **and** hold nothing (no items, no group memberships, no loans as a borrower) are deleted. An unconfirmed account someone has put work into is kept: the app works without confirmation, and deleting a real person's things because a confirmation email went to spam would be worse than a taken address. One warning email (with a new confirmation link) goes out before; the deletion waits for the whole warning period after it, even when the job was off for a while.

Acceptance criteria:
- 23 days after sign-up (delete-after 30d minus warning-period 7d), an unused unconfirmed account gets one email in its language: sign-up date, a new confirmation link, the deletion date.
- It is deleted 30 days after sign-up, but never less than 7 days after the warning; its tokens go with it.
- Confirmed accounts and accounts with an item, a group or a borrowed loan are never warned or deleted. A warned account that gets confirmed or used loses its warning and is warned again if it becomes unused.
- A failed warning email leaves nothing recorded (no token, no warning) and is retried on the next run.
- Configurable through `UNCONFIRMED_CLEANUP_CRON`, `UNCONFIRMED_DELETE_AFTER`, `UNCONFIRMED_WARNING_PERIOD`; a warning period that doesn't fit before the deletion stops the app at startup.

Done:
- Flyway `V15__unconfirmed_account_cleanup.sql`: `app_user.deletion_warned_at`.
- `AppUserRepository.UNUSED_AND_UNCONFIRMED` (JPQL `not exists` subqueries) used by `findUnusedToWarn`, `findUnusedToDelete`, `deleteIfUnused` (re-checks everything in the delete statement itself, so an account confirmed or used since the select stays) and `forgetWarningsOfUsedAccounts`.
- `security.UnconfirmedAccountCleanup`: daily at 3:30, `run(Instant now)` for tests; each warning and each deletion in its own transaction (`TransactionTemplate`), so a failed email rolls back only that account's token and warning.
- `EmailVerificationService.newLink` split out of `send`, so the warning reuses the same one-time link.
- `mail.unconfirmed.*` texts in English and Czech.
- Tests: `UnconfirmedAccountCleanupTests` (11), `PostgresMigrationTest.unconfirmedAccountQueriesWorkOnPostgres` (CI only).
- Launch config `lendloop-cleanup-demo` (port 8097, packaged jar, in-memory db, job every 10 s, delete-after 90 s, warning 45 s).

Verified locally:
- `./mvnw test`: 322 run, 0 failures, 7 skipped (Testcontainers tests, no Docker here; CI runs them).
- Mutation checks, each restored afterwards: dropping the item condition fails 2 tests; deleting without waiting for the warning period fails 3; not forgetting warnings of used accounts fails 2.

Known limits:
- An item added in the same instant as the delete statement runs would be deleted with the account (on delete cascade); the window is one statement long.
- Like the reminder job, it assumes one running instance.

Not verified: the demo run (starting `lendloop-cleanup-demo` was declined in this scheduled run). To check: `./mvnw package -DskipTests`, start it, sign up, and watch the log for the warning email (~45 s) and "Deleted unconfirmed, unused user" (~90 s).

## 2026-11-13: Milestone 3r, change your email address

Why: half of next step 3. The email is the login name and where reset links go, but it could never change: someone who moved to a new address had to start a new account and lose their items, groups and loan history.

Design: the OWASP Authentication Cheat Sheet, "Changing a user's registered email address" (https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html#changing-a-users-registered-email-address), the variant without MFA: re-authenticate with the current password, store the new address as pending, send a time-limited link to the new address and an email to the old one. OWASP's no-MFA variant asks the old address to confirm too; Lendloop sends it a notice only (as the cheat sheet says Google does), because someone who lost the old mailbox must still be able to move. The notice says how to cancel and to change the password.

Acceptance criteria:
- Settings has a *Change email* form (new address + current password). Wrong passwords count like failed logins; the same address, a taken address and an invalid one are refused with a message by the field.
- The account keeps its old address until the link sent to the new one is used. Settings shows the pending address with *Cancel the change*.
- Opening the link shows a button; the POST changes the address, marks it confirmed, ends every other session and keeps this one (new session id). Without a login it goes to the login page.
- Used, replaced, cancelled, expired and made-up links give 404; an address someone signed up with in the meantime gives 409 and changes nothing.
- Password reset and sign-up confirmation links that went to the old address stop working.
- English and Czech texts, emails in the user's language.

Done:
- Flyway `V14__email_change.sql`: `email_change_token` (user, new_email, token hash, expiry), same shape as `email_verification_token`.
- `security.EmailChangeService` (request / pendingFor / cancel / newEmailFor / confirm), reusing `OneTimeTokens`, `LoginThrottle` and an `AttemptLimiter` (3 per account, 10 per IP an hour). `AppUser.changeEmail` sets the address and the confirmation time and ends all sessions.
- `security.EmailChangeController`: `POST /settings/email`, `POST /settings/email/cancel`, `GET`/`POST /change-email` (public, like `/verify-email`); templates `change-email.html`, `change-email-invalid.html` (404 and "taken" variants).
- `user.SettingsPage`: fills in the Settings page's forms and the pending address. Three controllers render that page after a failed post of their own form, and each used to add the others by hand.
- Tests: `EmailChangeTests` (14, with real login sessions so ended sessions show), `PostgresMigrationTest` +1 (CI only). The WebTest table list gained `email_change_token`.

Verified locally:
- `./mvnw test`: 310 run, 0 failures, 6 skipped (Testcontainers tests, no Docker here; CI runs them, including V14 on PostgreSQL).
- Mutation checks, each restored afterwards: not deleting the old reset links fails `linksSentToTheOldAddressStopWorking`; dropping the "taken" check at confirm fails `anAddressTakenInTheMeantimeIsNotStolen` (the unique constraint then throws); not ending sessions in `AppUser.changeEmail` fails `theLinkChangesTheAddressConfirmsItAndEndsOtherSessions`.

Known limit: two accounts confirming the same new address at the same instant would pass the "taken" check together; the unique constraint stops the second with a 500 instead of the 409 page.

Not verified: the browser check (starting the demo server was declined in this scheduled run).

## 2026-11-09: Milestone 3q, opt-in book covers

Why: the first item in the next steps. Books are the most common thing to lend, and a cover is the fastest way to recognise one in a list, but loading it from Open Library tells Open Library the viewer's IP address, so it has to be the viewer's own choice.

Acceptance criteria:
- A new *Book covers* checkbox in Settings, off for new and existing accounts, with a hint that says why.
- With it on, books with an ISBN show their cover on My things and on the group page; other items and users who left it off get no `<img>` and so make no request to Open Library.
- The cover URL is built only from a valid, normalised ISBN, and an empty `COVERS_BASE_URL` turns covers off for everyone.

Done:
- Flyway `V13__book_covers.sql`: `app_user.show_book_covers boolean default false not null`.
- `book.BookCovers` (`@Component("bookCovers")`): `url(isbn)` gives `{base}/b/isbn/{isbn13}-M.jpg` from the [Covers API](https://openlibrary.org/dev/docs/api/covers), or null for no/invalid ISBN or when covers are off. Templates call it as `${@bookCovers.url(item.isbn)}`.
- `NavigationAdvice.showCovers`: one `exists` query, only for GETs of `/items*` and `/groups*`.
- Shared `cover(item)` fragment: `loading="lazy"`, `referrerpolicy="no-referrer"`, `alt=""` (the title is next to it), fixed 56x84 size so the list doesn't jump while images load. Open Library returns a blank 1x1 image for unknown covers (not a 404), so the grey CSS background is the placeholder and no JavaScript `onerror` is needed.
- The item text moved into an `.item-text` wrapper so the cover sits beside it, also in the phone layout (where `.item` stacks vertically).
- Settings: the checkbox in its own fieldset, English and Czech texts.
- Tests: `BookCoversTest` (5, URL building, ISBN-10 normalised, invalid input gives no URL, off switch) and `BookCoverPagesTests` (6: off by default, only books with an ISBN, per viewer, My things, Settings on/off via the hidden-field convention, Czech texts).

Verified locally:
- `./mvnw test`: 295 run, 0 failures, 5 skipped (Testcontainers tests, no Docker here; CI runs them, including V13 on PostgreSQL).

Not verified: the browser check (starting the demo server was declined in this scheduled run), so the look of the covers on a phone and in dark mode, and a real cover loading from Open Library, are still to be checked with the `lendloop-memory-demo` launch config.

## 2026-11-09: CI, workflow-guard checks the workflows

Why: workflow-guard 0.4.0 can now be used as a GitHub Action, and this repository's workflows were already clean (PR #18), so a check keeps them that way.

Done: `.github/workflows/workflow-guard.yml` runs `Gallileee/workflow-guard` on pushes to main and on PRs that change `.github/workflows/**`, with a read-only token. The action is pinned to the v0.4.0 commit (by `workflow-guard --fix` itself) with `# v0.4.0` in a comment, so the existing Dependabot `github-actions` entry updates it.

Verified: `workflow-guard` locally reports 0 findings in both workflow files; the new check runs on the PR itself, since the PR adds a workflow.

## 2026-11-08: Milestone 3p, search that ignores accents

Why: next step 1. With Czech pages, people type Czech names for their things, but few bother with the háčky in a search box: "vrtacka" didn't find "Vrtačka".

Done:
- `SearchText.fold` (item package): lower case (`Locale.ROOT`), NFD decomposition, combining marks removed, a short list of letters that don't decompose (ł, ø, đ, ß, æ, œ, ı), then NFC. Lower-casing first matters: "İ" only gains its dot as a mark once lower-cased.
- `item.search_text` (not null, up to 2500 characters): the folded name and description with a newline between them, so a search can't run from the end of the name into the description (searches never contain a newline, whitespace is collapsed). `Item.update` keeps it in step, so creating and editing both fill it.
- **Flyway Java migration** `db.migration.V12__item_search_text`: adds the column, fills it for existing items in JDBC batches of 500, then makes it `not null`. Java, not SQL, because H2 has no `unaccent()` and PostgreSQL's needs an extension; this way both databases fold exactly alike and the rules are unit-tested.
- The group search (`GroupItemSpecs`) now does one `search_text like ?` instead of `lower(name) like ? or lower(description) like ?`, and `ItemFilter.likePattern()` folds the typed text the same way (the `%`/`_`/`\` escaping is unchanged).
- Tests: `SearchTextTest` (14), `SearchTextMigrationTest` (1, plain Flyway up to V11, insert items, then V12), `GroupSearchTests` +4, `ItemFilterTest` +1, `PostgresMigrationTest` extended (CI only). 284 in total locally.

Verified locally:
- `./mvnw test`: 284 run, 0 failures, 5 skipped (PostgreSQL, no Docker; CI runs them, including V12).
- Mutation check: with `likePattern()` lower-casing only (no folding), 3 tests fail (`accentsAreIgnoredWhicheverSideHasThem`, `aCzechSearchFromTheAddressBarWorks`, the new `ItemFilterTest` case). Restored afterwards.
- In the browser (`lendloop-memory-demo`, seeded with curl): the log shows V12 applied; on the Czech group page "vrtacka" found "Příklepová vrtačka", "cafe" found "Café stolek", and "ŽEBŘÍK" typed into the search box found "Žebřík" with the box keeping the typed text. No server errors.
- Also closed old next step 5: Settings' *Language of the emails* select saves Czech and still shows it after a reload; no horizontal overflow at 375 px.

Trade-offs:
- A stored, denormalised column instead of folding in the query: the query stays a plain LIKE on both databases, at the cost of keeping the column in step (one place, `Item.update`) and a re-fill migration if the folding rules ever change.
- The migration calls the app's `SearchText`, so re-running it on an old database later would use the folding rules of that day. Fine while the rules only grow; a change to them needs its own re-fill migration anyway.
- Still no stemming ("vrtačky" ≠ "vrtačka") or typo tolerance; PostgreSQL full-text search with a Czech dictionary would bring that but not run on H2.

## 2026-11-08: Milestone 3o, emails in each user's language

Why: next step 1. After 3n every page was Czech, but every email (reminders, notices, confirmation, password reset) was still English, so a Czech user got an English email about a Czech page.

Done:
- Flyway `V11__preferred_language.sql`: `app_user.preferred_language` (`'en'` by default, so existing accounts keep English).
- `AppUser.changeLanguage(Locale)` stores only a supported language; `getLocale()` falls back to English for anything unexpected in the column.
- **Where it's set:** at sign-up from the page language (`RegistrationController` takes the request's `Locale`), and on Settings with a new *Language of the emails* select (`@Pattern("en|cs")`; left out, the stored language stays).
- **Email texts moved to `messages*.properties`** (`mail.*` keys), written through `Messages.in(locale, code, args)`:
  - `ReminderMailer`: every email in its recipient's language, the item's quotation marks part of the text ("“Catan”" / "„Catan“"), the footer's list name from `emailList.*`, "1 day ago" / "před 1 dnem" / "před 8 dny" with a MessageFormat `choice`.
  - `PasswordResetService` and `EmailVerificationService`: subject and body in the account's language. The reset email follows the account, not the page it was asked from, since whoever asks may not own the account.
  - `Dates.format(date, locale)` for the dates in emails.
- `EmailList.description` (English only) is gone; the pages and emails both use `emailList.*`.
- English texts are unchanged word for word, so all the old email assertions pass as they were.
- Tests: `EmailLanguageTests` (5) and three Czech cases in `LoanReminderTests`. 264 in total.

Verified locally:
- `./mvnw test`: 264 run, 0 failures, 5 skipped (PostgreSQL, no Docker; CI runs them, including V11).
- Mutation check: with `ReminderMailer` forced to English, the three new Czech tests in `LoanReminderTests` fail. Restored afterwards.

Not verified: the Settings select in the browser (starting `lendloop-memory-demo` was declined in this scheduled run) and delivery through a real SMTP server.

Trade-offs:
- Czech greetings keep the name in the nominative ("Dobrý den, Sam,"), as on the pages: a typed name can't be put into the vocative reliably. The Czech texts are phrased so no other name needs a case either ("Půjčuje vám to Alex", "má to Grandma").
- Switching the page language with the footer links doesn't change the email language; that's a separate, explicit choice in Settings, so trying out the other language doesn't change your emails.

## 2026-11-08: Milestone 3n, Czech translation (part 2: all remaining pages and the flash messages)

Why: next step 1. After part 1 a Czech user still got an English *My things*, group page, *Loans* and *Settings*, and every message after an action was English, so most pages mixed both languages.

Done:
- **Message codes instead of sentences in Java.**
  - `web.RuleException` (implements Spring's `MessageSourceResolvable`): a code plus arguments. `LoanRuleException` and `GroupService.GroupRuleException` extend it, so `LoanService`, `Loan` and `GroupService` throw `loan.rule.alreadyAsked` instead of an English sentence. `getMessage()` is the code, for logs.
  - `web.Messages`: resolves a code (or a `RuleException`) in the request's language. Controllers build the flash message with it when the action runs; that request comes from the same browser as the next page, so the language matches.
  - The ISBN lookup puts codes in the model (`#{${lookupError}}` in the template); the wrong-current-password errors are `rejectValue` codes; `@ValidIsbn` uses `{validation.isbn}`.
- **Enums**: `Category.label` is gone; `Category.messageCode` (`category.GAME`) and `EmailList.messageCode` point at the texts. Loan statuses in the history use `loan.status.<NAME>`.
- **Templates**: My things, the item form, Groups, a group's page (including the confirm dialogs, the copy button's "Copied" and the invite's expiry), joining and the invalid-invite page, Loans, Settings and Unsubscribe. Every page sets `<html lang>` from the page language.
- **`Dates.localDateTime`**: the invite expiry as "10 Nov 2026, 14:30" or "10. 11. 2026 14:30". The fixed English formatter in `GroupController` is gone. Loan flash messages now use `Dates.local` too.
- **Czech names aren't declined.** A name typed by a user can't be put into the right case automatically, so the Czech texts put names where the nominative works: "Žádost odmítnuta (Sam).", "půjčuje Sam", "Skupinu teď vlastní Sam".
- Tests: `CzechPagesTests` (7) and two new checks in `MessagesConsistencyTest` (every category, loan status and email list has both texts; every page template sets `th:lang`). Eight older assertions changed: `&#39;` for apostrophes that now go through `th:text`, "Sam wants to borrow Catan" without the `<span>`s, and the field-error codes. 256 in total.

Verified locally:
- `./mvnw test`: 256 run, 0 failures, 5 skipped (PostgreSQL, no Docker; CI runs them).
- Mutation check: with `Messages` forced to English, the two flash-message tests in `CzechPagesTests` fail. Restored afterwards.
- In the browser (`lendloop-memory-demo`, 375 px, two accounts seeded with curl, logged in as the owner through the Czech login form):
  - *Moje věci* with Czech categories ("Desková hra", "Nářadí", "Kniha").
  - On *Půjčky*, "Jana si chce půjčit Catan"; *Půjčit* gave the flash "„Catan“ je půjčené: Jana, vrátit do 22. 11. 2026."
  - On the group page: the invite expiry "15. 11. 2026 17:27"; a search for "Vrtačka" typed into the form found 1 of 3 ("1 z 3"); the *Spravovat* menu fits the screen (`scrollWidth` 375).
  - On *Nastavení*, a wrong current password gave "Toto není vaše současné heslo."
  - No server errors in the log.

Trade-offs:
- Flash messages are resolved when the action runs, not when the next page renders. Simpler (a plain string in the session), and the language only differs if someone switches it between the two requests.
- Emails stay English until each user's language is stored (next step).
- Texts split around a link (`group.things.none` + link + `group.things.none.after`) keep the links in the template, at the cost of a few half-sentence keys.

## 2026-11-08: CI, actions pinned to commit SHAs

Why: [workflow-guard](https://github.com/Gallileee/workflow-guard) flagged `actions/checkout@v4` and `actions/setup-java@v4` (WG001): a tag can be moved to other code, a commit SHA can't. It also flagged the token left in `.git/config` (WG006).

Done:
- `workflow-guard --fix` pinned both actions to the commit their `v4` tag points to, keeping `# v4` in a comment. Only those two lines changed.
- `persist-credentials: false` on checkout: the job only builds and tests, nothing pushes.
- New `.github/dependabot.yml` (GitHub Actions only, monthly): Dependabot reads the `# v4` comment and updates SHA and comment together, so the pins don't go stale.

Verified: `workflow-guard` reports 0 findings; CI runs on the PR.

## 2026-11-08: Milestone 3m, Czech translation (part 1: language switching and account pages)

Why: next steps 1 and 2. The owner and the first users are Czech, and the app was English only.

Browser check of 3l first (next step 1), on `lendloop-memory-demo` at 375 px with two accounts seeded through curl: the *Manage* menu opens inside the page (no horizontal scroll, `scrollWidth` 375), and renaming the group works through the form. Nothing to fix.

Done:
- **`web.LanguageResolver`** (replaces Spring Boot's `localeResolver` bean): the `lendloop-lang` cookie if it holds a supported language, otherwise the best match from `Accept-Language` (`Locale.lookup`), otherwise English. Only English and Czech ever come out, so a hand-made cookie or header can't put another language into `<html lang>`. The cookie is HttpOnly, SameSite=Lax, one year.
- **`web.LanguageConfig`**: an interceptor that switches on `?lang=cs` / `?lang=en`. A GET is fine: it only changes how this browser's pages look. Unknown values are ignored.
- **`messages.properties` / `messages_cs.properties`**: the texts of the top bar, the email banner, the due-date badge, a new footer with the *English / Čeština* switcher (on every page), log in, sign up, forgotten password (+ sent), new password (+ expired link), email confirmation (+ expired link) and the error page.
- **Form errors**: every Bean Validation message is now a key (`{validation.max60}`), resolved by Spring Boot's MessageSource interpolator, plus the "email already registered" and "enter the email you signed up with" errors.
- **`Dates.local(date)`**: "17 Nov 2026" or "17. 11. 2026" by page language; `format()` stays English for flash messages and emails, and outside a request (the reminder job) `local()` is English too.
- Tests: `LanguageTests` (8), `LanguageResolverTest` (3), `MessagesConsistencyTest` (2). Four older assertions now expect `&#39;` because the texts come through `th:text`, which escapes apostrophes. 247 in total.

Found by the tests: with `Accept-Language` missing, the pages came out **Czech**, because this machine's JVM locale is `cs_CZ` and Spring's MessageSource falls back to the system locale when there's no `messages_en`. `spring.messages.fallback-to-system-locale=false` fixes it, but it has to be in `src/test/resources/application.properties` too: that file replaces the main one in tests rather than adding to it. A server with a Czech default locale would have shown Czech to English browsers.

Verified locally:
- `./mvnw test`: 247 run, 0 failures, 5 skipped (PostgreSQL, no Docker; CI runs them).
- The fallback bug above was a real failing run (the tests went red on this machine before the fix).
- In the browser (`lendloop-memory-demo`, 375 px): the browser pane sends Czech, so `/login` came up Czech by itself. *English* switched it and the cookie kept English on `/register` despite the Czech browser. `?lang=cs` and an empty sign-up showed the Czech field errors. The Czech "Check your email" page reads correctly (the leading space in `forgot.sent.after` is escaped as `\ `). No horizontal overflow.

Trade-offs:
- `?lang=` drops the page's other query parameters (a group search), to keep the footer a plain link.
- Untranslated pages keep `<html lang="en">` while their top bar may be Czech, until they're translated too.
- Flash messages are built in Java as English strings; they need message codes (and the emails a locale per user) before they can be translated.

## 2026-11-07: Milestone 3l, group management

Why: next step 1. A group couldn't be renamed or deleted, the owner couldn't remove anyone (e.g. a flatmate who moved out), and the owner could never leave because nobody could take over.

Done:
- `GroupService`:
  - `rename` (same validation as a new group);
  - `removeMember`: also replaces the invite link, because the removed person knows the old one and could rejoin with it. Agreed loans are left alone;
  - `handOver`: the owner and the chosen member swap roles in one transaction (never two owners or none). The old owner stays in as a member and may then leave;
  - `delete`: needs the group's name typed again (exact, trimmed). Memberships are deleted with one bulk statement, then the group. Items and loans belong to people, so they stay.
  - A shared `ownership` check: non-members get 404 (as before, the group's existence isn't revealed), members who aren't the owner get 403. A named user who isn't in the group gives 404 (`MemberNotFoundException`).
  - Rule breaks the owner can cause (removing themselves, handing over to themselves, a wrong name) are a `GroupRuleException` shown as a flash error.
- `GroupController`: `POST /groups/{id}/rename`, `/members/{userId}/remove`, `/owner`, `/delete`. All POST with CSRF.
- Group page: a *Manage* menu next to each other member for the owner (*Make owner*, *Remove*, each with a confirm dialog), and a *Group settings* card (rename; delete with the name typed in). The owner's leave error now says to hand over or delete.
- No migration needed: the roles already lived in `group_member.role`.
- Tests: `GroupManagementTests` (11), `GroupTests` message updated. 234 in total locally.

Found by the tests: deleting the group failed with `TransientPropertyValueException`. The owner's membership, loaded earlier in the same transaction, still pointed at the group. The bulk delete now clears the persistence context (`@Modifying(clearAutomatically = true)`), and the group is deleted by id.

Verified locally:
- `./mvnw test`: 234 run, 0 failures, 5 skipped (PostgreSQL, no Docker; CI runs them).
- Mutation check: without the invite replacement in `removeMember`, `removingAMemberEndsTheirAccessAndReplacesTheInviteLink` fails. Restored afterwards.

Not verified: the page in a browser. Starting `lendloop-memory-demo` was declined in this automated run. To check by hand: start it, sign up two accounts, create a group, join with the second one, then as the owner try *Manage* → *Make owner* / *Remove*, rename, and delete with a wrong and the right name, also at 375 px (the *Manage* menu is absolutely positioned and could overflow on a phone).

Trade-offs:
- Removing a member doesn't cancel their open borrow requests. The item's owner still decides; cancelling would need a "do they still share any group" check per request.
- The typed-name check is case-sensitive, like GitHub's, so "flat 4b" doesn't delete "Flat 4B".
- No email to a removed member or a new owner yet.

## 2026-11-06: Milestone 3k, email confirmation at sign-up

Why: next step 1. Anyone could sign up with someone else's address, and that person would then get our loan reminders. Confirming the address first is also expected before a deployment.

Done:
- Flyway `V10__email_verification.sql`: `app_user.email_verified_at` (null = not confirmed), existing accounts set to their `created_at`, and `email_verification_token` (same shape as `password_reset_token`).
- **`OneTimeTokens`** (security package): the token code taken out of `PasswordResetService` (256 random bits as base64url, format check, SHA-256 hash), now shared by both kinds of link.
- `EmailVerificationService`:
  - `sendLink` right after sign-up; `resend` from Settings (3 per account, 10 per IP an hour, through an `AttemptLimiter`); `verify` marks the address confirmed and deletes the user's tokens.
  - Links work for 48 hours, and a newer link deletes the older one.
- `EmailVerificationController`: `GET /verify-email` shows a *Confirm my email* button and `POST /verify-email` confirms (open without login). Mail scanners open links in emails by themselves, so a confirming GET could confirm an address nobody read. Unknown, used or expired links get a 404 page.
- **Soft gate**, not a login block: `AppUser.mayBeEmailed(list)` = confirmed and switched on, used by `LoanReminderJob` for borrowers and owners. Logging in still works, because Lendloop's emails are optional and nobody should be locked out by a missing email.
- `RegistrationController` sends the link; a failing mail server is logged and the account is still created (the token rolls back, Settings can send a new one).
- A password reset also confirms the address (`PasswordResetService.resetPassword`).
- UI: a banner under the top bar on every page until confirmed (`NavigationAdvice.emailUnconfirmed`, read from the database so a link opened in another browser counts at once; the `topbar` fragment is now a `th:block`, so no page template changed), an *Email address* section on Settings with *Send the link again*, and notices on login and Settings.
- Tests: `EmailVerificationTests` (12), `LoanReminderTests` +2, `PasswordResetTests` +1, `PostgresMigrationTest` +1 (CI only). 223 in total locally.

Verified locally:
- `./mvnw test`: 223 run, 0 failures, 5 skipped (PostgreSQL, no Docker; CI runs them, including V10).
- Mutation check: with `mayBeEmailed` ignoring the confirmation, both new `LoanReminderTests` fail. Restored afterwards.

Not verified: the pages in a browser. Starting `lendloop-memory-demo` was declined in this automated run. To check by hand: start it, sign up, read the link with `preview_logs` (search `verify-email?token=`), check the banner, *Send the link again* on Settings, then confirm and check the banner is gone (also at 375 px).

Trade-offs:
- One more primary-key query per page view (the banner). It could ride along in the session principal, but then a link opened in another browser wouldn't clear the banner until the next login.
- Unconfirmed accounts are kept forever; a cleanup job could delete them after some weeks.

## 2026-11-06: Milestone 3j, change password and log out other sessions

Why: next step 1, picked by the owner. After a reset (or a leaked password), sessions opened by whoever knew the old password stayed logged in. There was also no way to change a known password.

Done:
- Flyway `V9__session_version.sql`: `app_user.session_version int default 0`.
- `AppUser.changePasswordHash` now also calls `endAllSessions()` (raises the version), so the password reset from 3i ends sessions too.
- `AppUserDetails` carries `sessionVersion`.
- `SessionVersionFilter`, registered before `AuthorizationFilter`:
  - On each logged-in request it compares the version with `AppUserRepository.findSessionVersion(id)` (one column by primary key).
  - On a mismatch, or if the account is gone, it logs out (session invalidated) and redirects to `/login?ended`.
  - Chosen over Spring's `SessionRegistry`, which is in-memory and per instance and needs the concurrency-control setup. The price is one query per request.
- `AccountSecurityService` + `AccountSecurityController` (security package):
  - `POST /settings/password`: the current password is required. Wrong guesses go through `LoginThrottle` (same limits and pause as logins). Then the new password is set, the version raised, and the current session refreshed under a **new session id** (`changeSessionId`).
  - `POST /settings/sessions`: raises the version and refreshes the current session, so only this browser stays logged in.
- `CurrentSession` component: refreshes the principal in the session. `SettingsController` (name change) uses it instead of its own copy.
- Settings page: *Change password* and *Other devices* sections. Typed passwords are never echoed back. The login page explains `?ended`.
- Tests: `AccountSecurityTests` (10), using real login sessions as devices. 207 in total.

Verified locally:
- `./mvnw test`: 207 run, 0 failures, 4 skipped (PostgreSQL, no Docker; CI runs them, including V9).
- Mutation checks, each restored afterwards:
  - Without the filter registration, 4 of 10 `AccountSecurityTests` fail.
  - Without refreshing the current session after a password change, `changingThePasswordLogsOutOtherDevicesButNotThisOne` fails.
- In the browser (`lendloop-memory-demo`):
  - Signed up and logged in through the real forms. A second "device" (curl with its own cookies) logged in too.
  - Changing the password in Settings showed "Password changed…" and the browser stayed logged in. The curl session's next request went to `/login?ended`, then to `/login`.
  - Settings at 375 px: no horizontal overflow, and both new sections look right. No server errors.

Trade-offs:
- One extra query per logged-in request; fine at this size, and it could be cached for a few seconds if needed.
- "Log out everywhere else" can't list devices (no session registry); it ends all of them.

## 2026-11-06: Milestone 3i, password reset by email

Why: next step 1, picked by the owner. A forgotten password meant a lost account, which blocks any deployment.

Done:
- Flyway `V8__password_reset.sql`: `password_reset_token` (user, `token_hash` unique, `expires_at`, `created_at`), deleted with the user.
- `PasswordResetService` (security package):
  - **Request:** limited to 3 per email and 10 per IP an hour by an `AttemptLimiter`. Expired tokens are deleted, the user's older tokens too (only the newest link works). Then 32 `SecureRandom` bytes as unpadded base64url, a SHA-256 hex hash stored, and the link emailed (30 minutes).
  - Unknown email, limit reached: nothing is sent, and the caller can't tell.
  - **Reset:** the token's format is checked before any lookup. Then lookup by hash and expiry check, the new password encoded, all the user's tokens deleted (single use), and the email's login pause cleared.
  - SHA-256, not BCrypt, for the token: a 256-bit random token can't be guessed from a fast hash, unlike a password.
- `PasswordResetController`: `/forgot-password` (GET form, POST, then PRG to `/forgot-password/sent`), `/reset-password` (GET form with a hidden token, POST). An unknown, used or expired link gets a 404 "doesn't work any more" page. Password errors re-render the form with the link still usable. A failing mail server is logged and shown like a success (the transaction rolls back, so no dead token is left).
- `ResetPasswordForm`: the sign-up password rules (10+ characters, ≤72 UTF-8 bytes, repeated).
- Login page: *Forgot your password?*, a link from the pause message, and "Password changed" after a reset.
- Refactoring:
  - **`mail.Mailer`** now builds and sends every email, with the `List-Unsubscribe` headers only when an unsubscribe URL is given. A reset email has none: the user asked for it, so it isn't a notification. `ReminderMailer` only writes the texts now.
  - **`AttemptLimiter`** is the sliding window taken out of `LoginThrottle`, which now extends it.
- `WebTest` empties `password_reset_token` and clears the reset limits.
- Tests: `PasswordResetTests` (14). `PostgresMigrationTest` runs two requests on PostgreSQL (the delete queries, then "only the newest link"). 197 in total.

Verified locally:
- `./mvnw test`: 197 run, 0 failures, 4 skipped (PostgreSQL, no Docker; CI runs them).
- Mutation check: without deleting the tokens after a reset, `aLinkWorksOnlyOnce` fails (the link worked twice). Restored afterwards.
- On the running demo (`lendloop-memory-demo`), through the app's own forms (in-page requests, because the browser pane was hidden):
  - Sign-up, then *Forgot your password* with a differently cased email showed the "Check your email" page. The logged email had the link.
  - The link showed the form, and a short password gave "Use at least 10 characters".
  - A valid one led to the login page's "Password changed".
  - The same link again gave 404 "This link doesn't work any more". The old password failed and the new one logged in. No server errors.

Not verified: a screenshot of the new pages (the pane was hidden) and delivery through a real SMTP server.

Trade-offs:
- Open sessions elsewhere stay logged in after a reset (no session registry yet).
- Timing can still tell whether an account exists (sending takes longer). Sending asynchronously would fix it, at the cost of losing the rollback on a failed send.

## 2026-11-06: Milestone 3h, failed-login limits

Why: next step 1, picked by the owner. Without a limit, a script could try passwords on an account as fast as BCrypt allows. OWASP's authentication cheat sheet recommends throttling failed logins per account. Unlike a permanent lockout, a short pause can't be abused to lock someone out for good.

Done:
- `LoginThrottle` (security package): a sliding window of failed logins, in memory.
  - Keys `email:<lower-cased>` (5 per 15 min) and `ip:<address>` (30 per 15 min), configurable (`LOGIN_*`).
  - Only the last `max` failure times are kept per key. Blocked while the oldest of them is inside the window; `blockedFor` returns the remaining wait.
  - Failures while blocked aren't counted, so a pause always ends. A success clears the email but not the IP, so logging into your own account between guesses doesn't reset it.
  - Memory: at most 100,000 keys and emails cut to 320 characters, plus `@Scheduled` purging every 10 min.
- `LoginThrottleFilter` before `UsernamePasswordAuthenticationFilter` (so after the CSRF check): a blocked `POST /login` goes to `/login?blocked` without the password being checked. It's not a `@Component`, because Spring Boot would also register it as a plain servlet filter.
- `SecurityConfig`: counting success and failure handlers.
  - The success handler still goes back to the saved page, else `/items`, like `defaultSuccessUrl` did.
  - The attempt that reaches the limit already shows the pause message.
- Login page: "Too many failed attempts… paused for up to 15 minutes".
- `WebTest` clears the throttle after each test (MockMvc requests share one IP).
- Tests: `LoginThrottleTest` (8, movable clock) and `LoginRateLimitTests` (6). 182 in total.

**Bug found by the tests:** the filter first matched `request.getServletPath()`. That's empty in MockMvc, and in general it depends on how the servlet is mapped, so the filter never ran. It now compares the request URI without the context path.

Verified locally:
- `./mvnw test`: 182 run, 0 failures, 3 skipped (PostgreSQL, no Docker; CI runs them).
- In the browser (`lendloop-memory-demo`): through the real form, 4 wrong passwords gave "Wrong email or password" and the 5th gave the pause message. Then the right password was also refused with the pause message, and the log shows "Refused a login from 127.0.0.1 … (allowed again in 893 s)". No server errors.

Trade-offs:
- In memory instead of the database or Redis: no migration and no new dependency (Bucket4j would add one). It's forgotten on restart and assumes one instance, like the reminder job.
- Per-account limits let someone pause another person's logins for 15 minutes. That's accepted: the pause is short, and a CAPTCHA would be heavier than this app needs.
- Behind a proxy the IP rule needs `server.forward-headers-strategy`, or all users share one IP and its limit of 30.

## 2026-11-06: Milestone 3g, one-click unsubscribe (RFC 8058)

Why: next step 1, picked by the owner. Gmail and Yahoo have required one-click unsubscribe from bulk senders since 2024, and before this, turning emails off needed a login.

Done:
- `EmailList` enum (`BORROWED`, `LENT`), one per switch on the Settings page. `AppUser.turnOff(list)` and `wants(list)`.
- `UnsubscribeLinks`: `/unsubscribe?user=…&list=…&sig=…`, where `sig` is HMAC-SHA256 over `unsubscribe:<id>:<list>` (base64url).
  - Checked with `MessageDigest.isEqual` (constant time). Malformed parameters give "invalid", never an exception.
  - Nothing stored, no expiry: the worst a leaked link can do is turn one email off, and the user can turn it back on.
  - Secret: `lendloop.unsubscribe.secret` / `UNSUBSCRIBE_SECRET`, at least 32 characters, else startup fails. Not set: a random one per run plus a warning (local runs).
- `UnsubscribeController`:
  - GET shows "Stop these emails?" with a POST button. Mail scanners open links, so a GET changes nothing.
  - POST turns the list off. It's what the button and the mail provider's one-click POST (`List-Unsubscribe=One-Click`) send. It's idempotent.
  - Bad link or deleted account: the same 404 page.
- `SecurityConfig`: `/unsubscribe` is public and the only path without CSRF, because the provider's POST has no cookies or token. The signature does that job.
- `ReminderMailer` now sends a `MimeMessage` (a `SimpleMailMessage` can't carry extra headers), with `List-Unsubscribe: <link>` and `List-Unsubscribe-Post: List-Unsubscribe=One-Click`. The footer says which kind of email this is, gives the same link and the Settings link. Borrower reminders link to `BORROWED`, owner notices and reminders to `LENT`.
- Tests: `UnsubscribeLinksTest` (15, no Spring), `UnsubscribeTests` (6), `LoanReminderTests` now captures MIME messages and checks both headers and that the borrower and owner get different lists. 168 in total.

Verified locally:
- `./mvnw test`: 168 run, 0 failures, 3 skipped (PostgreSQL, no Docker; CI runs them).
- Mutation check: without the CSRF exception for `/unsubscribe`, 4 of the 6 `UnsubscribeTests` fail. Restored afterwards.
- In the browser (`lendloop-memory-demo`, which now sets a demo-only secret so a link can be computed by hand):
  - Logged out, a computed link showed "Stop these emails?" and *Unsubscribe* turned off borrow reminders.
  - A curl POST with `List-Unsubscribe=One-Click` and no cookies turned off the lent-out notices (200). The same signature with another user id got 404.
  - After logging in, Settings showed both boxes unticked. No server errors.

Not verified: a real mail client's Unsubscribe button. That needs a real domain with DKIM.

Trade-offs:
- Stateless signed links over a token table: no migration and nothing to clean up. The price is no per-link revocation (only rotating the secret).
- The user id is visible in the link. It isn't secret, and the signature is what authorises.

## 2026-11-05: Milestone 3f, search and filter on the group page

Why: next step 1 in this log. Once a group has more than a screenful of things, scrolling is the only way to find the drill. Every lending / library app has a search box and category filter, and "is it free now?" is the first question before asking.

Done:
- `ItemFilter` record (group package): text, category, "free right now", parsed leniently from raw query parameters. An unknown category or `available=yes` is dropped, not a 400 on a GET. Text is trimmed, whitespace collapsed, cut to 100 characters.
- `GroupItemSpecs`: the group page's query is now built with **Spring Data JPA Specifications** (Criteria API) instead of the fixed `ItemRepository.findLendableInGroup` JPQL, which is removed.
  - Only the parts of the filter that are set become predicates. The alternative, one JPQL query with `(:q is null or …)`, binds untyped nulls, which PostgreSQL often rejects.
  - Text: `lower(name) like` or `lower(description) like` (author is in the description for books). If the text is a valid ISBN (any format), also `isbn = <ISBN-13>`.
  - **`%`, `_` and `\` from the user are escaped**, and the LIKE gets an explicit escape character. Without the explicit `escape`, newer Hibernate versions emit `escape ''` on PostgreSQL, which would make the backslash escaping useless.
  - "Free right now": `not exists` an `ACTIVE` loan for the item.
  - The owner is fetch-joined (open-in-view is off), skipped for the count query.
  - Order: name ignoring case, then id (a `Sort` with `ignoreCase()`).
- `GroupService.page(groupId, userId, filter)`: `GroupPage` now carries the filter, the matching `items` and `lendableCount` (one extra count query only when a filter is active).
- Group page: a GET search form (`role="search"`, labelled fields, values kept), "2 of 9" in the count, *Clear*, and "Nothing matches your search" separate from "Nobody has anything to lend yet". One column on phones.
- Tests: `ItemFilterTest` (13, no Spring), `GroupSearchTests` (10, `WebTest`), `PostgresMigrationTest` checks the escaped LIKE, the ISBN branch and `not exists` on PostgreSQL. 147 in total.

Verified locally:
- `./mvnw test`: 147 run, 0 failures, 3 skipped (PostgreSQL, no Docker). CI: 147 run, 0 skipped.
- Mutation check: removing the `%` escaping makes `GroupSearchTests.wildcardsInTheSearchAreTakenLiterally` fail. Restored afterwards.

Not verified locally: the form in a browser (starting the demo server was declined in this automated run). To check by hand: start the `lendloop-memory-demo` launch config (port 8093), register two accounts, put a few items in a group, then try a search, a category, "Free right now" and the layout at 375 px and around 600 px wide (four columns in one row on desktop).

Trade-offs:
- Substring LIKE over full-text search: no extra infrastructure and works on H2 and PostgreSQL alike; no ranking or typo tolerance, and no index use. A group holds tens to hundreds of things.
- No pagination: same reasoning. `JpaSpecificationExecutor.findAll(spec, pageable)` makes it a small change later.
- Book covers from `covers.openlibrary.org` left out: they'd reveal every viewer's IP address to Open Library, so they need an opt-in setting first.

## 2026-11-05: Milestone 3e, owner reminders for loans outside the app

Why: next step 1, chosen by the owner. A borrower outside the app has no email address, so after 3c nobody got the "due tomorrow" reminder or the weekly overdue ones for these loans. The owner only got one overdue notice.

Done:
- `LoanReminderJob`: for a loan to someone outside the app, the owner gets the borrower's schedule (`Loan.reminderDueOn`): the day before, then the first overdue day and weekly. One email per day, not a reminder plus the one-off owner notice.
  - A failed email is not recorded and is retried next run. The owner is the only recipient, so a retry can't remind anyone twice (unlike in-app loans, where the owner notice isn't retried).
  - Governed by the existing "notices about things I lent out" switch (`notify_lent_overdue`), whose label on the Settings page now says so. No migration.
- `ReminderMailer.writeOwnerReminder`: "“Dune” is due back from Grandma tomorrow" / "“Dune” is overdue at Grandma", explaining that Grandma isn't on Lendloop, so the reminder comes to the owner.
- Name suggestions in the Lend form: `LoanRepository.findOutsiderNamesOf` (this owner's earlier names, most recently used first, at most 50) feeds one `<datalist>` on My things.
  - When lending, a name equal to an earlier one ignoring case keeps the earlier spelling, so "grandma" is the same Grandma.
- Tests:
  - `LoanReminderTests`: the old "owner hears once" test is replaced by 3 tests: the full schedule, the switch off, and a retry.
  - `OutsideLoanTests` +1: suggestions per owner, and spelling reuse.
  - `PostgresMigrationTest`: the name query (group by / order by max / limit) on PostgreSQL.
  - 124 in total.

Verified locally:
- `./mvnw test`: 121 passed, 3 skipped (PostgreSQL, no Docker; CI runs them).

Not verified locally: the datalist in a browser. It's the browser's own dropdown; the HTML is covered by `OutsideLoanTests`.

## 2026-11-05: Milestone 3d, book details from an ISBN (Open Library)

Why: next step 2 in this log, and books are the most common thing lent between friends. Typing the title and author by hand is the slowest part of adding one. [Open Library's API](https://openlibrary.org/developers/api) is free and needs no key. It only asks frequent users to send a `User-Agent` with the app name and a contact.

Done:
- `book` package (`item` depends on it, not the other way round):
  - `Isbn` record: parses what people type (ISBN-10 with `X`, ISBN-13, hyphens, spaces), checks the check digit and always holds ISBN-13.
  - `@ValidIsbn`: a Bean Validation constraint, blank or valid.
  - `BookLookup` interface and `BookInfo` record. `BookInfo` turns a book into the item name ("Title: Subtitle", ≤ 100) and description ("By A, B · Publisher, date", ≤ 1000).
  - `OpenLibraryClient` uses Spring's `RestClient` on the JDK `HttpClient`, with a 3 s connect / 5 s read timeout and redirects followed:
    - `GET /isbn/{isbn}.json` gives the **edition**, not the work. That's the copy on the shelf, e.g. a translation with its own title and publisher. It redirects to `/books/OL…M.json`.
    - Then `GET /authors/OL…A.json` for at most 3 authors. A failing author is skipped. An author key from the response is only put into a URL if it matches `/authors/OL\d+A`.
    - 404 means not found; other errors and timeouts raise `BookLookupUnavailableException`.
  - Config: `lendloop.openlibrary.base-url` / `user-agent` (`OPENLIBRARY_*` variables). The tests point it at `openlibrary.invalid`, so a mistake can never call out.
- Flyway `V7__item_isbn.sql`: `item.isbn varchar(13)` with a "13 characters" check. The form keeps what was typed; the service stores ISBN-13.
- Add item page: a separate **GET** form, "Adding a book? Look it up by ISBN" (`/items/new?isbn=…`). It only reads; nothing is saved until the item form is submitted.
  - Found: name, description, category Book and ISBN are filled in.
  - Unknown: category and ISBN are still filled in.
  - Invalid or over 30 characters: a message, and no call.
  - Open Library down: a friendly message, and the details go to the log.
- An ISBN field on the item form (add and edit), and "ISBN 978…" on My things.
- **Fixed the phone layout of the Lend form (from 3c).** At 375 px the open form made the page 556 px wide and cut off *Lend it*. The cause: the mobile rule `.item-actions form { display: flex }` also hit the form nested in `<details>`. It now only targets `.item-actions > form`, and the action row wraps.
- Tests: `IsbnTest` (20), `BookInfoTest` (4), `OpenLibraryClientTest` (6, `MockRestServiceServer`), `IsbnLookupTests` (8, `@MockitoBean BookLookup`). 121 in total.

Verified locally:
- `./mvnw test`: 118 passed, 3 skipped (PostgreSQL, no Docker; CI runs them, including V7 on PostgreSQL).
- Against the real Open Library, with a temporary test (deleted afterwards):
  - `0-14-032872-6` → "Fantastic Mr. Fox", Roald Dahl, Puffin, October 1, 1988 (through the `/isbn` → `/books` redirect).
  - `9780441013593` → "Dune", Frank Herbert, Ace Trade.
- In the browser, using a new `lendloop-memory-demo` launch config (port 8093, in-memory H2), because an older instance from 3 Nov on port 8080 still held the H2 file:
  - The lookup filled in the form; *Add item* saved it, and My things shows the description and "ISBN 9780140328721".
  - `12345` gives the invalid-ISBN message.
  - No horizontal overflow at 375 px.
  - Also did the open browser check from 3b/3c: Settings at 375 px is fine with both boxes ticked. The Lend form had the overflow bug above; it is fixed and re-checked (page width 375 = viewport), and the desktop layout is unchanged.

Trade-offs:
- The lookup is synchronous during a page load, up to 1 + 3 calls. Fine for a form someone is filling in; the timeouts keep it bounded.
- No cache: one user rarely looks up the same ISBN twice.
- Edition data over the search API's work-level data: more accurate for the owner's copy, but authors cost extra calls.

## 2026-11-04: Milestone 3c, lending to someone outside the app

Why: next step 1 in this log. Every single-user lending tracker lets you type a borrower's name or pick a contact, because many borrowers will never install the app (e.g. [Borrow : Loan Reminder](https://apps.apple.com/app/id1168418139), [Who Has My Stuff?](https://f-droid.org/en/packages/de.freewarepoint.whohasmystuff/)). Without it, LendLoop could only record loans inside a group.

Done:
- Flyway `V6__outside_borrowers.sql`:
  - `loan.borrower_id` is nullable, new `loan.borrower_name varchar(60)`.
  - `ck_loan_one_borrower`: exactly one of the two is set.
  - `ck_loan_outside_never_requested`: a named borrower's loan is only ever `ACTIVE` or `RETURNED`.
- `Loan.toOutsider(item, name, dueDate, now)` creates the loan directly as `ACTIVE`. New `isOutsideApp()`, `isBorrowedBy(userId)` and `getBorrowerDisplayName()`, so templates and emails never dereference a null borrower.
- `LoanService.lendToOutsider`: only the owner's item (otherwise 404), the name is trimmed with line breaks / tabs / control characters collapsed to one space (it goes into email subjects), 1–60 characters, the same due-date limits as approving (shared `requireValidDueDate`), and not while the item is already out.
  - Works for items that aren't shared with groups: lending in person doesn't need a group.
  - `dueDateRange()` gives both pages the same min / suggested (+14 days) / max for the date input; `LoanController.DEFAULT_LOAN_DAYS` moved into `LoanService`.
- `POST /loans/outside` (PRG back to My things) and a **Lend** disclosure form on each item at home on My things.
- **All loan queries now `left join fetch l.borrower`.** An inner fetch join silently drops loans without a borrower; this was the main risk of the change. `findRecentClosed` filters on the join alias `b.id` instead of `l.borrower.id`.
- Templates: Loans shows "with Grandma" + a "Not on Lendloop" tag; history and the group page use `isBorrowedBy(...)` instead of `loan.borrower.id`, which would throw on a null borrower. Group members only see "On loan".
- Reminder job: no borrower email for outside loans; the owner's one-off overdue notice works as before ("“Dune” is overdue at Grandma").
- Tests: `OutsideLoanTests` (6, new), `LoanTest` +1 (20), `LoanReminderTests` +1 (9), `PostgresMigrationTest` extended (outside loan through the left-joined queries on PostgreSQL). 83 in total.

Verified locally:
- `./mvnw test`: 80 passed, 3 skipped (PostgreSQL, no Docker; CI runs them, including V6 on PostgreSQL).
- Mutation check: putting back the inner `join fetch l.borrower` in `findForOwner` makes `OutsideLoanTests.theOwnerLendsToSomeoneOutsideTheApp` fail. Reverted afterwards.

Not verified locally: the Lend form in a browser (starting the local server was declined again in this automated run). To check by hand: `./mvnw spring-boot:run`, open My things, click **Lend** on an item, type a name, and check My things, Loans and the phone layout (375 px) of the open form.

Trade-offs:
- A plain name, no contacts table: simplest thing that records the loan. The same person typed twice is two names (see next steps).
- Outside borrowers have no email, so they get no reminders; the owner only gets the one overdue notice, not weekly ones.

## 2026-11-03: Milestone 3b, email settings and the owner's overdue notice

Done:
- Flyway `V5__notification_settings.sql`: `app_user.remind_borrowed` and `app_user.notify_lent_overdue`, both `default true not null`, so existing users keep getting reminders.
- **Settings page** (`/settings`, linked from your name in the top bar): `SettingsForm`, `SettingsService`, `SettingsController`, `settings.html`.
  - Change the display name (same rules as sign-up) and the two email switches.
  - The principal in the session is replaced after saving, so the top bar shows the new name at once. Since Spring Security 6 a changed `SecurityContext` isn't saved automatically, so the controller calls `HttpSessionSecurityContextRepository.saveContext`.
- **Owner notice:** `Loan.ownerNoticeDueOn(today)` is true together with the borrower's *first* overdue reminder only. The email: "“Catan” is overdue at Sam".
- `LoanReminderJob` checks both switches. A loan is recorded as handled even if nobody wanted an email, so the owner notice stays a one-off.
  - A failed borrower email: not recorded, retried next run (as before), and the owner isn't emailed yet either.
  - A failed owner email: only logged. Retrying it would send the borrower's reminder twice.
- Every email ends with a link to the Settings page (common advice: give a preferences link in every notification email, and only offer settings the system enforces).
- `ReminderMailer`: shared `mail(...)` and `deliver(...)`; the owner notice reuses the header-injection protection.
- Tests: `SettingsTests` (6), `LoanReminderTests` +3 (8), `LoanTest` +1 (19). 75 in total.

Verified locally:
- `./mvnw test`: 72 passed, 3 skipped (PostgreSQL, no Docker; CI runs them, including V5 on PostgreSQL through `ddl-auto=validate`).

Not verified locally: the Settings page in a browser (starting the local server was declined in this automated run). To check by hand: `./mvnw spring-boot:run`, log in, click your name, rename yourself and untick a box, and check the top bar and that the boxes stay unticked after a reload.

## 2026-11-03: Milestone 3a, due-date reminders by email

Done:
- `spring-boot-starter-mail`; Flyway `V4__loan_reminders.sql` adds `loan.last_reminder_on`.
- `Loan.reminderDueOn(today)` decides which email is due, as a pure method like the other loan rules:
  - the day before the due date: `DUE_TOMORROW`;
  - the first overdue day, then every 7 days: `OVERDUE`;
  - nothing if a reminder already went out today, or the loan isn't active.
- `LoanReminderJob`: `@Scheduled` (cron from `lendloop.reminders.cron`, default 08:00, `-` disables it; `@EnableScheduling` on the app).
  - Loads active loans due by tomorrow (one fetch-join query), sends, then records the day with an `update` that only touches `last_reminder_on`, so it can't overwrite a "returned" made meanwhile.
  - A `MailException` is logged and not recorded, so it's retried next run; the other loans still get theirs.
- `ReminderMailer`: plain-text emails with a link to `/loans` (`lendloop.base-url`).
  - Uses `ObjectProvider<JavaMailSender>`: Spring Boot only creates a sender when `spring.mail.host` is set; without one the email is logged. So the zero-setup local run still works.
  - Control characters in item and user names are replaced by spaces, so a name can't add mail headers.
- Mailpit (`axllent/mailpit:v1.33`) in `compose.yaml`; mail variables in `.env.example` and the README.
- Tests: `LoanTest` +2 (7 cases), `LoanReminderTests` (5, mocked `JavaMailSender`), `PostgresMigrationTest` checks the new query and update on PostgreSQL.

Trade-offs:
- A reminder is recorded even when mail isn't configured and it only went to the log, so configuring mail later doesn't send a backlog.
- "Due tomorrow" can arrive on the day the loan was approved if the due date is tomorrow.
- One app instance assumed (no distributed lock such as ShedLock).

Verified locally:
- `./mvnw test`: 62 passed, 3 skipped (PostgreSQL, no Docker; CI runs them).
- Packaged jar on port 8092 with the cron set to every 15 s and a demo loan due tomorrow in the local H2 database: Flyway applied V4, the first run logged the "“Catan” is due back tomorrow" email to Friend with the link, and the next run sent 0. The demo loan row was deleted afterwards.

Not verified locally: sending through a real SMTP server / Mailpit (no Docker here). The mail path is covered by the mocked `JavaMailSender` tests only.

## 2026-11-03: All HTTP tests run without a test transaction

Follow-up to the `LazyInitializationException` found in milestone 2b.

Done:
- New `WebTest` base class (`@SpringBootTest` + MockMvc, **not** `@Transactional`):
  - empties `loan`, `item`, `group_member`, `app_group`, `app_user` after each test, children first;
  - asserts that these are all the app's tables, so a future migration can't add a table whose rows leak between tests.
- `RegistrationTests`, `ItemControllerTests`, `GroupTests` and `LoanFlowTests` extend it. `LoanFlowTests` lost its own copy of the cleanup.
- `LoanConstraintTests` stays transactional: it only uses repositories, no HTTP, so it has no "after the transaction" step to protect.

Result: all 52 local tests still pass, so items, groups and registration had no hidden lazy-loading bug.

Proof that the tests now catch this class of bug: removing the `join fetch` from `GroupMemberRepository.findByGroupIdAndUserId` makes `GroupTests` fail with `LazyInitializationException` (before, under `@Transactional`, it would have passed). The change was reverted after the check.

## 2026-11-03: Milestone 2b, loans

Done:
- Flyway `V3__loans.sql`: a `loan` table with a status check constraint and "active loans have a due date".
  - **One active loan per item** and **one open request per person and item**. On PostgreSQL these would be partial unique indexes, but H2 has none. Instead, nullable copy columns (`active_item_id`, `open_request_item_id` + `open_request_borrower_id`) are filled only while the rule applies, and normal unique constraints ignore their NULLs. This works on both databases.
- `Loan` entity = state machine:
  - `approve`, `decline`, `cancel`, `markReturned` check the current status, throw `LoanRuleException` with a user-facing message otherwise, and keep the copy columns in sync.
  - `isOverdueOn(today)`.
- `LoanService` checks who may act (otherwise 404):
  - **Borrower:** request (needs a shared group, a lendable item that isn't theirs, the item not lent out, no open request already) and cancel.
  - **Owner:** approve with a due date (today to +365 days), decline and mark returned.
  - The repository flushes inside the method, so a race hits the unique constraint as a `DataIntegrityViolationException`, which the controller reports as a normal message.
- `LoanController` (PRG with flash messages), `loans/list.html` with sections:
  - waiting for your answer (date input, default +14 days),
  - lent out, borrowed by you, your requests, history (last 20).
- Group page: *Ask to borrow* (with an optional message) / *Requested* / *On loan* / *You have it* / *Lent to X*.
- My things: *Lent to X, Due ...*. A lent-out item can't be deleted (that would cascade-delete the loan).
- Top bar: *Loans* link with a badge counting requests that wait for you (one count query per GET).
- `Dates` bean for English dates in templates (`${@dates.format(d)}`) and "today" from the shared `Clock`.
- Tests:
  - `LoanTest`: 13, pure unit tests, parameterized over every forbidden transition.
  - `LoanFlowTests`: 10.
  - `LoanConstraintTests`: 3.
  - `PostgresMigrationTest` +1: loan queries with `nulls last` / `limit`, and the constraint on PostgreSQL.
  - 55 in total.

**Bug found in the browser, not by the tests:** asking to borrow failed with `LazyInitializationException`. The controller read the item owner's name after the service's transaction had ended, and open-in-view is off.
- The MockMvc tests passed because `@Transactional` test classes run every request inside the test's transaction, so the Hibernate session never closes.
- Fix: `ItemRepository.findWithOwnerById` (fetch join).
- `LoanFlowTests` now runs **without** a test transaction and empties the tables after each test. With the old code it fails with the same exception (checked by temporarily reverting the fix).
- The other MockMvc test classes are still transactional and could hide the same kind of bug (next step 2).

Verified locally:
- `./mvnw test`: 52 passed, 3 skipped (PostgreSQL, no Docker; CI runs them).
- In the browser with two accounts:
  - Friend withdrew the request left over from the crash, then asked again from the group: "Asked Demo for 'Catan'", and the group page shows *Requested*.
  - Demo saw badge 1 and the message, with a date input defaulting to 17 Nov 2026 (min today, max +1 year). *Lend it* -> "Lent 'Catan' to Friend until 17 Nov 2026".
  - My things showed *Lent to Friend, Due 17 Nov 2026*. Deleting was refused with the message.
  - *It's back* -> "'Catan' is back", and the history shows Returned and Cancelled.
  - No horizontal overflow at 375 px, and no server exceptions after the fix.

## 2026-11-03: Milestone 2a, groups with invite links

Done:
- Flyway `V2__groups.sql`:
  - `app_group`: name, unique invite token, expiry.
  - `group_member`: role OWNER / MEMBER, `unique (group_id, user_id)`.
- `group` package:
  - `AppGroup`, `GroupMember`, repositories (fetch joins, because open-in-view is off).
  - `InviteTokens`: `SecureRandom`, 32 bytes, Base64url.
  - `GroupService` with a `Clock` bean.
  - `GroupController`, `JoinController`.
- **Rules:**
  - Only members see a group; anyone else gets 404.
  - Only the owner sees and replaces the invite link; a member gets 403.
  - The owner can't leave.
  - Links expire after 7 days, and a new link disables the old one.
- **Join flow:**
  - `GET /join/{token}` only asks to confirm and `POST` joins, so link previews in chat apps can't join anyone.
  - A logged-out user is taken through login and back. For that, `defaultSuccessUrl` no longer always goes to `/items`.
  - Joining twice keeps one membership: a check, plus the unique constraint for a race. That race is handled in the controller, outside the transaction: a failed insert marks the transaction rollback-only, so catching the exception inside the `@Transactional` method would still fail at commit.
- The group page lists the members' lendable items with the owner's name, the members, the invite link with a Copy button, *Make a new link* and *Leave group*.
- Top bar navigation (*My things* / *Groups*) via a `@ControllerAdvice`, since Thymeleaf 3.1 no longer exposes `#request`.
- `Referrer-Policy: same-origin` so tokens in URLs aren't sent to other sites.
- Tests: `GroupTests` (11), `PostgresMigrationTest` extended with the group queries. 28 tests in total.

Found in the browser: the invite expiry showed as "10 lis 2026" on a Czech browser (Thymeleaf formats with the request locale) in an otherwise English UI. It is now formatted in English in the controller.

Verified locally:
- `./mvnw test`: 26 passed, 2 skipped (PostgreSQL, no Docker).
- In the browser (`spring-boot:run`):
  - Creating a group shows the invite link and the owner's lendable item.
  - Logging out and opening the link leads to login; the second account was registered and logged in, and came back to "Join Flat 4B?".
  - Joining shows the group with *Catan · from Demo*, members Demo (Owner) and Friend, and *Leave group*.
  - No horizontal overflow at 375 px.
  - The fixed date reads "10 Nov 2026, 15:09".

Not verified locally: the PostgreSQL tests (CI runs them). Screenshots timed out in this session, so the phone layout was checked by measuring overflow, not by looking.

## 2026-11-03: Milestone 1, accounts and own items

Why this project: a search for apps people ask for found a gap. Lending trackers exist only as single-user iPhone apps, and the one open-source app (Lendix) is archived. An HN commenter asked for a library of owned / wanted / lendable things. The owner approved the proposal and a public repo `Gallileee/lendloop`.

Done:
- Spring Boot 4.1.2 project (from start.spring.io) on Java 17, Maven Wrapper, package by feature.
- Flyway `V1__users_and_items.sql` (`app_user`, `item`), written to run on both PostgreSQL and H2 in PostgreSQL mode; Hibernate `ddl-auto=validate`.
- Sign-up (`/register`):
  - Bean Validation: email format, name ≤ 60, password ≥ 10 characters and ≤ 72 UTF-8 bytes (BCrypt's limit), passwords must match.
  - The email is trimmed and lower-cased. Duplicates are caught by both a check and the unique constraint (race).
  - Passwords are stored with the delegating encoder (`{bcrypt}`).
- Login with email (`/login`), logout. CSRF on, everything except login / sign-up / CSS requires a login.
- Items (`/items`): list, add, edit, delete, "can be lent" switch, 7 categories. The service scopes every query to the owner, and someone else's id gives 404.
- Thymeleaf pages, light and dark CSS, phone layout, an error page for 404 / 500.
- Tests: 15 MockMvc / Spring Boot tests on H2, plus `PostgresMigrationTest` (Testcontainers, skipped without Docker).
- CI: GitHub Actions `./mvnw -B verify` on Java 17 (has Docker, so the PostgreSQL test runs there).
- `compose.yaml` (PostgreSQL 17) and `.env.example`, README, MIT license.

Found by the tests: an email with a trailing space (e.g. pasted) failed `@Email` before the service could trim it. The form setter now trims.

Verified locally (JDK 17.0.1, Maven 3.10 via the wrapper):
- `./mvnw test`: 15 passed, 1 skipped (PostgreSQL test, no Docker on this machine).
- In the browser (`spring-boot:run`, port 8091):
  - Sign-up shows the server-side error for a short password.
  - A valid sign-up redirects to login with a confirmation.
  - Login works with a differently cased email.
  - An added item appears with its category and status.
  - `/items/999/edit` shows the 404 page.
  - Every form field has a label; no horizontal overflow at 375 px.

Not verified locally: the PostgreSQL test (needs Docker). CI runs it.

## Next steps (in order)

1. Remembered devices on Settings, each with a button to log it out.
2. A live instance: the owner creates the Render, Neon and mail accounts (an SMTP provider, or Resend with a verified domain and an API key for `MAIL_TRANSPORT=http`) and follows docs/DEPLOY.md; then check the sign-up email (try SMTP port 2525 first; if it times out, switch to `http`) and the client IP in the login-limit log. If reminders get skipped while asleep: a scheduled wake-up request.
3. Request emails: if owners use the daily email, maybe let them choose its hour, or offer the same for the borrower's answers.
4. Search: typo results next to real matches as a lower SearchRank tier, if a check with real group data shows they don't flood short searches.
