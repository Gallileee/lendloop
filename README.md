# LendLoop

A shared lending library for a group of friends, flatmates or a dorm: everyone lists the things they're happy to lend (books, tools, board games, a tent), friends ask to borrow them, and both sides can see who has what and when it's due back.

**[Try it](https://lendloop-3fxp.onrender.com)**. It is on free hosting; if nobody has kept it awake, the first page takes a minute and a half.

## Why

People keep asking online for an app that tracks what they own, what they want and what they've lent out ([Ask HN, Aug 2026](https://news.ycombinator.com/item?id=49259602)). The apps that exist today are single-user iPhone apps ([Borrowed](https://apps.apple.com/us/app/id1538284368), [The Give-Back Log](https://apps.apple.com/app/id6767269640), [BorrowHub](https://apps.apple.com/pg/app/borrowhub/id6755054243)). The only open-source one, [Lendix](https://github.com/ow9t/lendix), was archived in December 2025. None of them is shared between people, so only the lender remembers the loan. LendLoop makes it a two-sided record inside a group.

## Status

**Milestones 1 and 2 are done**, and milestone 3 has started: accounts, your own items, groups with invite links, loans from request to return, loans to people who aren't on the app, email reminders about due dates, a Settings page to choose which emails you get, book details from an ISBN, search on the group page (ignoring accents and Czech word endings, forgiving one typo), group management, changing your email address, asking for more time on a loan, a waiting list for things that are taken, asking a group for a thing nobody has listed, and English/Czech pages and emails (see [Roadmap](#roadmap)).

## Features

- **Sign up and log in** with email and password.
  - Emails are trimmed and compared case-insensitively.
  - Passwords need at least 10 characters with no composition rules (NIST SP 800-63B). They're stored as BCrypt hashes, and anything BCrypt would silently truncate (over 72 bytes) is rejected.
  - **Failed logins are limited** (`LoginThrottle`): after 5 failures for one email address, or 30 from one IP address, within 15 minutes, logins are paused. The pause ends when the oldest of those failures is 15 minutes old.
    - While paused, even the right password is refused without being checked, so a lucky guess isn't revealed.
    - Unknown emails count the same as real ones, so the answer doesn't tell which accounts exist.
    - A successful login clears that email's count, but not the IP's.
  - **Confirm your email:** sign-up emails a one-time link (48 hours; only its SHA-256 hash is stored).
    - Until it's opened, the app works as usual but **sends no reminders or notices** to that address, and every page shows a banner. A typo, or someone else's address, so never gets our emails.
    - Opening the link shows a *Confirm my email* button; the POST confirms. A GET that confirmed would let a mail provider's link scanner confirm an address nobody read.
    - Settings shows the address as confirmed or not, with *Send the link again* (a newer link turns off the older; at most 3 an hour per account, 10 per IP).
    - Using a password reset link also confirms the address, since it proves the same thing. Accounts from before this feature count as confirmed.
    - **Unconfirmed accounts nobody uses are deleted**, so an address typed by mistake doesn't stay taken: no confirmation, no items, no groups and nothing borrowed. 23 days after sign-up a daily job emails a new link and the deletion date; 30 days after sign-up, and at least 7 days after that email, the account is deleted. An account someone has put something into is never deleted, and a warned account that is confirmed or used loses its warning (it gets a new one if it becomes unused again). A failed warning email is tried again the next day, and nobody is deleted without one. Once warned, the banner on every page and the email section of Settings show the deletion date (until the account is confirmed or gets an item, a group or a loan).
  - **Forgot your password?** (link on the login page) emails a link to choose a new one:
    - The link holds 256 random bits and works **once, for 30 minutes**. Asking again turns off the older link.
    - Only a SHA-256 hash of it is stored, so someone who can read the database still can't use a link.
    - The answer is the same whether or not the account exists, even if sending fails. At most 3 requests per email and 10 per IP an hour.
    - The new password follows the sign-up rules. Resetting also ends a login pause, so you can log in straight away.
  - **Change password** on Settings (asks for the current one; wrong guesses count like failed logins) and **Log out everywhere else**.
  - **Change email** on Settings, following the [OWASP Authentication Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html#changing-a-users-registered-email-address):
    - Asks for the new address and the current password (wrong guesses count like failed logins). An address that is already yours or someone else's is refused.
    - The new address waits as *pending* (shown on Settings, with *Cancel the change*) and gets a one-time link (24 hours, hash only, a newer request turns off the older; at most 3 requests an hour per account, 10 per IP). The old address gets a notice without a link, saying how to cancel.
    - Until the link is opened, nothing changes: you keep logging in with the old address, so a typo can't lock you out.
    - Opening the link shows a button (like the sign-up confirmation); the POST changes the address, marks it confirmed and **ends every other session**. Reset and confirmation links that went to the old address stop working. If someone signed up with the new address in the meantime, the change is refused.
  - **Delete account** at the bottom of Settings (GDPR Art. 17, right to erasure):
    - Asks for the current password; wrong guesses count like failed logins.
    - Deleting and approving one of your requests at the same moment can't cross: both lock your account's row first, so either the loan blocks the deletion or the owner reads that the request no longer exists.
    - Refused while you own a group that has other members (hand it over or delete it first) or a loan with another account isn't returned yet. Settings lists what is in the way instead of the form, and the server checks again on the post. Loans to people outside the app don't block.
    - Deletes groups you are the only member of, your memberships, your things with every loan and request about them, your own requests, and your tokens. Other sessions end on their next request.
    - **Loans you returned stay in the owner's history, anonymous** (V21 `borrower_deleted`): the owner sees "to a deleted account" with the item, and the row keeps the due date and the days it was lent and returned, and nothing about you: no user, no name, no message, no exact times that could be matched with an email or a log. The database refuses a deleted borrower on any other kind of loan or with a message left. Log lines about a loan's emails name neither the user nor the address: for a failed one they give the kind of error (and the provider's HTTP status), not its message. Settings says before the password what stays.
    - **The other person on an open request is told by email** (`DeletedAccountRequests`): "Sam is no longer on Lendloop, so the request for “Catan” was closed. You don't need to set it aside." It has only the name and the item, which they already saw, never the email address or the request's message, and nothing is stored. The usual rules for request emails apply, with one email per person. Settings says so before the password. The emails go out after the commit, in the background, so a mail server that fails or hangs can't undo the deletion or hold up the logout.
    - Screenshots: [the form on a phone](docs/screenshots/settings-delete-account-375.png), [what blocks it, in Czech](docs/screenshots/settings-delete-blocked-cs-1440.png).
  - A password change, a reset, or *Log out everywhere else* **ends every other session**:
    - Each account has a `session_version`, raised by those actions, and each session remembers the number it logged in with.
    - `SessionVersionFilter` compares the two on every logged-in request (one column by primary key) and logs out a stale session with "You were logged out because…". This works without a session registry and with several app instances.
    - The browser that made the change stays logged in, and gets a new session id after a password change.
  - **Keep me logged in on this device** (a checkbox, off by default) lasts 30 days, over restarts of the server and the browser (`RememberedLogins`, V29 `remembered_login`). Plan, with the alternatives in Spring and why not: [docs/plans/2027-01-01-stay-logged-in.md](docs/plans/2027-01-01-stay-logged-in.md). Screenshot: [the login page on a phone](docs/screenshots/login-remember-375.png).
    - The cookie holds 256 random bits and the database only their SHA-256 hash, with the account's `session_version`. So everything in the previous point ends remembered devices too, and logging out makes a copied cookie worthless.
    - **A form that was open during a restart can still be sent.** The CSRF token is in a cookie instead of the session, `HttpOnly`, `SameSite=Lax` and, in production, `Secure` with the `__Host-` prefix, so a neighbouring subdomain can't plant one.
- **My things:** add, edit and delete items with a name, category, optional description and a "friends can ask to borrow it" switch.
  - **Search and filters** (`MyThingsFilter`): text in the name or description or an ISBN, matched like on the group page (no accents, Czech word endings), by category, and by state (can be lent now, lent out, not lending). The search is in the address, so it can be bookmarked, and the list has 20 things on a page in name order.
- **A photo of each item** (V25 `item_photo`): added, replaced or removed on the item form, shown on My things, the group page and the item's loan history. Screenshots: [My things](docs/screenshots/photos-my-things-1440.png), [the form on a phone, dark, in Czech](docs/screenshots/photos-form-cs-375.png).
  - JPEG or PNG up to 10 MB and 25 megapixels, recognised by the content, not the name. WebP, HEIC and GIF aren't supported, and the form says so.
  - The uploaded file is never stored. `ImageFile` cuts it down to what is needed to draw it, `PhotoConverter` checks its size before decoding any pixel, and the pixels become two new JPEGs (1200 and 320 px) turned the right way up. So location, other camera data and anything hidden in the file are gone.
  - Only people who can see the item get its photo: the owner, and while it is lendable, people in a group with the owner. Others get 404. Photos are sent as `image/jpeg` with `nosniff`, and only the viewer's own browser may keep them, for a day; a new photo has a new address.
  - Lists only know a photo's address, so they never load picture data.
- **Add a book by its ISBN.** Type or scan the 10 or 13 digits on Add item and *Look it up*: the title, authors, publisher and date are filled in from [Open Library](https://openlibrary.org/developers/api) (free, no API key), and you check them before saving. ISBN-10 and ISBN-13 are both accepted with or without hyphens, the check digit is verified, and the ISBN is stored as ISBN-13. If Open Library is slow (3 s connect / 5 s read timeout), down, or doesn't know the book, you get a message and fill it in by hand.
- **Book covers (opt-in).** Turn on *Book covers* in Settings and books with an ISBN show their cover on My things and the group page, from the [Open Library Covers API](https://openlibrary.org/dev/docs/api/covers). Off by default: your browser loads each picture from Open Library, which then sees your IP address. The images are lazy-loaded and sent without a referrer; a book without a cover shows a grey placeholder. Each user decides for themselves, whoever owns the book.
- **Ownership is enforced on the server.** Every item query is scoped to the logged-in user, and someone else's item answers 404, so its existence isn't revealed.
- **Groups** of friends:
  - Create a group and share its **invite link**. It holds a random 256-bit token and expires after 7 days.
  - The group page lists the members and everything they mark as lendable, with who owns it.
  - **Search the group's things:** by text in the name or description (so a book's author works too), ignoring case and accents ("vrtacka" finds "Vrtačka", "cafe" finds "Café") and Czech word endings ("vrtačky", "vrtačkou" and "vrtačce" find "Vrtačka", "knize" finds "Kniha"; a light suffix stemmer after Dolamic & Savoy, matched on whole words in order), by category, and "free right now" (leaves out what's lent out). Typing or scanning an ISBN in any format finds the book. Typed searches list the closest matches first: the exact name (or the book's ISBN), then a name starting with the words, then the words elsewhere in the name, part of a word, another word form, and last the description; name order within each step. When the typed text finds nothing, things with the same words and **one letter wrong** are shown instead, with a note saying so ("vrtacak" or "rtačky" finds "Vrtačka", "herbrt" finds Frank Herbert's books): one edit after Damerau (a letter left out, added, changed, or two swapped) for words of 5+ letters, also on the Czech stem when the typed word has an ending; shorter words must match the start of a word, and the words must still be in order. A search that finds something never gets look-alikes added. The search is a plain GET form, so a search can be bookmarked or shared, and the count shows "2 of 9". `%` and `_` in the search box are taken literally.
  - Only members can see a group (others get 404). Only its owner (at first, whoever created it) manages the invite link: they can make a new one, which disables the old one at once.
  - **Managing a group** (owner only; other members get 403):
    - **Rename** it, with the same rules as a new group.
    - **Remove a member.** The invite link is replaced at the same time, since the removed person knows the old one. Loans already agreed carry on: the thing still has to come back.
    - **Hand the group over** to another member. The two roles swap in one transaction, so there is always exactly one owner. The old owner stays as a member and may then leave.
    - **Delete** it, after typing its name again (like deleting a GitHub repository). Only the group and its memberships go; everyone's things and loans stay.
  - Members can leave a group. The owner can't, so a group always has someone who manages it; they hand it over or delete it instead.
  - **Open requests close when people stop sharing a group.** Leaving, being removed or the group being deleted closes every unanswered borrow request between two people who now share no group, in both directions (status *Closed: no shared group*, V19 `LAPSED`), and the confirmation says how many. Requests between people who are still together in another group stay open, and agreed loans carry on.
- **"Does anyone have…?"** (`WantedItems`, V26) on a group's page: ask for a thing nobody has listed, with an optional note and the last day you need it (at most 90 days ahead, 5 open questions per person).
  - *I have one* opens the new-item form with the name filled in. Once it's saved, the asker gets one email with a link to the item, and the group sees it under the question.
  - Asking emails nobody; the group sees it on the page. An answer is one email per person who has one, part of the borrow-request emails.
  - Only the group's members can see or answer it (others get 404), and only the asker can close it (*Found it* or *Take it back*). It also goes when the asker leaves the group or deletes the account: its foreign key is to the membership. Screenshot: [on a phone](docs/screenshots/wanted-group-375.png).
- **Invite links are safe to paste into a chat.**
  - Opening the link only asks "Join …?". Joining needs a POST, so a chat app's link preview can't add anyone.
  - Someone logged out is sent to the login page (or sign-up) and then back to the invite.
  - Following the link again doesn't create a second membership: there's a check, plus a unique constraint for two clicks at the same moment.
  - Pages send `Referrer-Policy: same-origin`, so tokens in URLs never leak to other sites.
- **Loans**, from asking to giving back:
  - On a group page, a member can **ask to borrow** someone else's item, with an optional message.
  - The owner sees the request under **Loans** (with a badge in the top bar) and either **lends it** with a return date (default 14 days, at most a year) or **declines**.
  - The borrower can withdraw a request until it's answered.
  - The owner confirms when it's back (**It's back**).
  - Loans past their date say "Overdue since ..." in words, not just in colour.
  - My things shows "Lent to Sam, Due 17 Nov 2026". A lent-out item can't be deleted.
  - **An item's loan history** (`/items/{id}/history`, from **History** on My things or the item's name in the Loans history): who had it, from when to when, and "Returned on time" or "Returned 3 days late", newest first, 20 per page. Only its owner can open it; anyone else, including people who borrowed it, gets 404. Requests that never became a loan aren't listed. Screenshots: [desktop](docs/screenshots/item-history-1440.png), [phone, Czech, dark](docs/screenshots/item-history-cs-375.png).
  - **Lending to someone who isn't on LendLoop** (a neighbour, a grandparent): on My things, **Lend** takes their name and a return date, and the loan starts right away. It shows under Loans with a "Not on Lendloop" tag and is returned like any other. Group members only see "On loan", not the name. Such a borrower gets no emails, but the owner still gets the overdue notice.
  - Who may do what is enforced on the server. Only the owner answers and confirms the return, and only the borrower withdraws; anyone else gets 404. You can only ask people you share a group with.
- **Due-date reminders by email.** A daily job (8:00 by default) emails the borrower:
  - the day before the due date ("“Catan” is due back tomorrow");
  - on the first day a loan is overdue, then once a week until it's returned.
  - The owner gets one email on the first overdue day too ("“Catan” is overdue at Sam"), not the weekly ones.
  - Lent to someone outside the app? They have no email here, so the owner gets their reminders instead, to pass on in person: "“Dune” is due back from Grandma tomorrow", then overdue on the first day and weekly until it's marked as returned.
  - Each email is recorded on the loan as it's sent, so a second run or a restart the same day sends nothing twice. A failed email is retried on the next run and doesn't stop the others.
  - Without a mail server configured, the emails are written to the log instead, so the app still runs with zero setup. `docker compose up -d` starts [Mailpit](https://mailpit.axllent.org/), which catches them at http://localhost:8025.
- **Reserve a thing for certain days** (V27): a request can be for days, from the first to the last, also while someone else has the thing (then from the day after it is due). The owner agrees on *Loans*, it waits there under *Coming up*, and the owner marks it as handed over. Screenshots: [Anna's loans](docs/screenshots/reservations-loans-1200.png), [asking on a phone, in Czech](docs/screenshots/reservations-ask-cs-375.png).
  - A reservation is a loan that hasn't started (status `RESERVED`), so its history, emails, a left group and a deleted account work as for any other request.
  - Several people can ask for the same days, and the owner chooses. Two reservations never overlap: everything that takes a thing for some days (agreeing, lending, handing over, more time) locks the item's row and checks. So a loan has to be back the day before the next reservation, and the date fields end there.
  - The group page shows when a thing is taken, and only its owner sees by whom.
  - Both sides are emailed the day before (the owner also reads who still has the thing), and when the other one calls it off. The calendar link has the days.
  - A request or reservation whose last day has passed closes by itself (`EXPIRED`), just after midnight.
- **Ask for more time** (V24): a borrower proposes a later return date on *Loans*, with an optional note, and the owner accepts or declines it there. One open request per loan; the borrower can withdraw it.
  - Nothing changes until the owner accepts. Then the reminders and the calendar link use the new date, and the item's history says "Return date moved from 24 Nov 2026 to 1 Dec 2026".
  - The date has to be later than the current one and than today, at most a year ahead. The owner answers the date they saw: if the borrower has changed it meanwhile, they are asked to look again.
  - Both sides are emailed like for borrow requests. The owner's email goes out right away, also with one email a day, because the return date may come first.
  - Returning the item closes an open request. Returning, asking and answering lock the loan, so an accept that overlaps a return can't make it lent out again. Screenshot: [Anna's loans](docs/screenshots/more-time-1440.png).
- **A waiting list** (`WaitingList`, V28 `waiting`), so nobody who asked is left in the dark. Plan: [docs/plans/2026-12-29-waiting-list.md](docs/plans/2026-12-29-waiting-list.md). Screenshot: [Martin's loans on a phone](docs/screenshots/waiting-list-375.png).
  - When the owner gives a thing, or some days of it, to one person, every other request that can't be met any more closes as `TAKEN` and goes on the waiting list at the time it was made. The owner has nothing to decline. Its borrower reads, by email and on *Loans*, which days nearby are free, and can ask for other days with one press, stay in line, or stop waiting.
  - Anyone in the group can also wait for a thing that is taken, as soon as it's free or for certain days.
  - When it comes back, is called off or its days get free, the first in line has a turn: an email, and 24 hours (`WAITING_TURN`) in which nobody else can ask for those days. Then it's the next one's turn. It isn't a hold against the owner, who lends to whom they like; whoever loses a turn that way is told and keeps their place.
  - Each turn is announced once (twice only if the server stops while sending). If the email can't be sent, the next in line has the turn, the person is tried again every hour, and until then nobody has to wait for them. Turns are given right after a change, every ten minutes and at every start, and count from then, so a server that slept takes nobody's time.
  - When a thing is deleted or no longer lent, its open requests end, and whoever asked or waited is told. Leaving the group or deleting the account ends the wait, and the line moves on.
  - Nobody sees who is waiting, not even the owner, and no email says who has the thing. To join the line you need a confirmed address and the borrow-request emails turned on; otherwise the app says so instead of promising an email.
- **Borrow requests by email** (`RequestEmails`): the owner hears when a group member asks for something ("Sam would like to borrow “Catan”", with the request's message), and the borrower hears the answer ("Alex is lending you “Catan”" with the return date, or "Alex can't lend you “Catan” this time"). When the borrower withdraws a request, the owner hears it too ("Sam no longer needs “Catan”"), but only if they were emailed about the request; `loan.owner_emailed_at` (V18) records that. When a request closes because the two people no longer share a group, whoever didn't cause it is told: a borrower whose owner left or removed them gets "Your request for “Catan” was closed", and an owner whose borrower left gets "Sam's request for “Catan” was closed" (again only if they were emailed about the request). The person who left, removed someone or deleted the group gets nothing; they saw the count on the page. Someone with several closed requests gets one email per leave, removal or deletion that lists them all ("2 borrow requests were closed", each with the item and the other person, Czech plurals included), not one email each.
  - **One email a day instead of one per request** (`RequestDigestJob`, opt-in on Settings, V20 `request_digest`): an owner who ticks *Send new requests for my things in one email each evening* gets nothing when someone asks, and at 18:00 (`REQUEST_DIGEST_CRON`) one email listing every request that is still open, with each borrower's message ("2 new borrow requests"; a single request gets the usual email). A request withdrawn or answered before the evening isn't listed, and its withdrawal sends nothing. A failed digest is tried again the next evening.
  - Sent once the change is committed (a Spring `@TransactionalEventListener`), so a request that fails never sends an email, and a mail server that is down never undoes the request: the failure is logged, and the request is still on the Loans page.
  - The request's message is put on one line, so it can't fake the email's footer.
- **Due dates in your calendar** (`CalendarService`, V23 `calendar_token`): Settings makes a secret link that Google Calendar, Outlook or Apple Calendar subscribes to. It holds one all-day event for each thing you've borrowed or lent out, in the language of your emails, and a returned loan disappears.
  - Calendar apps can't log in, so the link is the key: 256 random bits, made only when you ask. You can replace it or turn it off (*Log out everywhere else* does that too), and the old one is then a 404 like any wrong link.
  - Names are escaped as the iCalendar format (RFC 5545) asks, so a line break in one can't add an event.
- **Settings** (click your name in the top bar): change your name, and turn each kind of email on or off (reminders about things you borrowed; notices about things you lent out, including the reminders for people outside the app; borrow requests, extra time and things you're waiting for), and choose to get new requests in one email a day. All emails are on by default (the daily email is off), and every email links to this page.
- **One-click unsubscribe from any email** (RFC 8058), no login needed:
  - Every email has a `List-Unsubscribe` and `List-Unsubscribe-Post: List-Unsubscribe=One-Click` header, so Gmail, Outlook and other mail apps show their own *Unsubscribe* button. The same link is in the footer: "Stop them: …".
  - The link turns off only the kind of email it came with (borrowed, lent out or requests), for only that person. It carries the user id and the list, signed with HMAC-SHA256 (`UNSUBSCRIBE_SECRET`), so a link can't be changed to someone else's account.
  - Opening the link only asks "Stop these emails?" and the button POSTs, because mail systems open links in emails to scan them. The mail provider's own POST needs no cookies or CSRF token (the signature proves the link is ours). Repeating it is harmless.
  - A forged, damaged or outdated link gets the same "This link doesn't work" page (404).
  - A new name shows in the top bar at once: the logged-in principal in the session is replaced on save.
- **The loan rules are a small state machine:** `REQUESTED -> ACTIVE -> RETURNED`, or `REQUESTED -> DECLINED / CANCELLED`. A loan to someone outside the app starts at `ACTIVE`.
  - The `Loan` entity refuses every other change.
  - The database checks that a loan names exactly one borrower (an app user *or* a typed name; neither only on a returned loan whose borrower deleted their account), and that only app users have open requests.
  - The database also guarantees one active loan per item and one open request per person and item, even when two requests race.
- **English and Czech**: the language follows the browser (`Accept-Language`), and the *English / Čeština* links at the bottom of every page switch it and remember the choice in a cookie. Every page is translated, including item categories, form errors, dates ("17. 11. 2026") and the messages shown after an action ("„Catan“ je půjčené: Sam, vrátit do 22. 11. 2026."). The texts live in `messages.properties` and `messages_cs.properties`; controllers and services only use message codes.
  - **Emails in each user's language.** Every account stores a language (`preferred_language`): the page language at sign-up, then whatever *Language of the emails* says in Settings. The reminders, the owner's notices, the confirmation and the password reset email are written in it, with dates to match ("Zítra, 17. 11. 2026, máte vrátit „Catan“."). Each recipient gets their own language, so a Czech borrower and an English owner of the same loan each read theirs. A reset email follows the account, not the page it was asked for from. Accounts from before keep English.
- Server-rendered pages that work without JavaScript (JavaScript only adds a confirmation before deleting), in light and dark mode, and usable on a phone.

## Tech stack

| Part | Choice | Why |
|---|---|---|
| Language | Java 17 or newer | The code is compiled for 17, the JDK most university machines have; the Docker image runs on 25 LTS, and CI tests both |
| Framework | Spring Boot 4.1 (Web MVC, Security, Data JPA, Validation) | The most common Java backend stack in job listings |
| Views | Thymeleaf, plain CSS | Server-rendered HTML: no build step, forms and CSRF protection work out of the box |
| Database | H2 (local default), PostgreSQL (production, CI) | Zero setup locally; the same Flyway migrations run on both |
| Migrations | Flyway | The schema is versioned in `src/main/resources/db/migration`, and Hibernate only validates it |
| Tests | JUnit 5, Spring MockMvc, Spring Security Test, Testcontainers | HTTP-level tests of the real app, plus one test on real PostgreSQL |

## Try it in a minute

The `demo` profile starts the app with three made-up flatmates, their things and a few months of loans (requested, lent out, overdue, returned, declined and so on), dated from today. Nothing to set up and no account to create: the login page has a button for each person. Everything is kept in memory, so a restart puts it back.

```bash
./mvnw spring-boot:run -Dspring-boot.run.profiles=demo          # Windows: mvnw.cmd
```

Open http://localhost:8080 and choose *Log in as Anna*. The same from the jar or with Docker:

```bash
./mvnw -DskipTests package && java -jar target/lendloop-0.0.1-SNAPSHOT.jar --spring.profiles.active=demo
docker build -t lendloop . && docker run --rm -p 127.0.0.1:8080:8080 -e SPRING_PROFILES_ACTIVE=demo lendloop
```

The password of the demo accounts is public (`demo-only-password`), so they exist only in this profile, and the app refuses to start it together with `prod` or on any database that isn't in memory. Screenshots: [the login page](docs/screenshots/demo-login-1440.png), [Anna's loans](docs/screenshots/demo-loans-1440.png).

## Run locally

Requirements: JDK 17 or newer. Maven isn't needed; the wrapper downloads it.

```bash
./mvnw spring-boot:run          # Windows: mvnw.cmd spring-boot:run
```

Open http://localhost:8080, create an account and add some things. Data is kept in `./data/` (an H2 file database, ignored by git). Delete that folder to start over.

### Configuration

| Variable | Default | Meaning |
|---|---|---|
| `PORT` | `8080` | HTTP port |
| `SPRING_DATASOURCE_URL` | H2 file in `./data` | JDBC URL, e.g. `jdbc:postgresql://localhost:5432/lendloop` |
| `SPRING_DATASOURCE_USERNAME` / `SPRING_DATASOURCE_PASSWORD` | `sa` / empty | Database credentials |
| `SPRING_MAIL_HOST` / `SPRING_MAIL_PORT` | not set | SMTP server for reminder emails (Mailpit: `localhost` / `1025`). Not set: emails go to the log |
| `MAIL_TRANSPORT` | `smtp` | How emails are sent: `smtp` (the server above, or the log) or `http`, [Resend](https://resend.com/docs/api-reference/emails/send-email)'s HTTP API, for hosts that block SMTP ports (see [docs/DEPLOY.md](docs/DEPLOY.md)). Any other value stops the app |
| `RESEND_API_KEY` | not set | Resend API key, needed (and only used) with `MAIL_TRANSPORT=http`. Keep it out of Git |
| `BASE_URL` | `http://localhost:${PORT}` | Public address of the app, for links in emails |
| `MAIL_FROM` | `Lendloop <no-reply@lendloop.local>` | Sender of the emails |
| `UNSUBSCRIBE_SECRET` | not set | Signs the unsubscribe links in emails, at least 32 characters (`openssl rand -base64 32`). Not set: a random secret per run, so links in emails stop working after a restart. **Set it in any deployment**; changing it invalidates all links already sent |
| `OPENLIBRARY_USER_AGENT` | `Lendloop/0.1 (+https://github.com/Gallileee/lendloop)` | Sent with ISBN lookups. Open Library asks regular API users to name their app and a contact, so add your email when you deploy |
| `OPENLIBRARY_BASE_URL` | `https://openlibrary.org` | Where ISBN lookups go |
| `COVERS_BASE_URL` | `https://covers.openlibrary.org` | Where browsers load book covers from (for users who turned them on). Empty: covers are off for everyone |
| `LOGIN_MAX_FAILURES_PER_EMAIL` / `LOGIN_MAX_FAILURES_PER_IP` / `LOGIN_WINDOW` | `5` / `30` / `15m` | Failed-login limits. Behind a reverse proxy the client IP must come from `X-Forwarded-For`, or every user shares the proxy's IP; the `prod` profile does that (see [Deploy](#deploy)) |
| `PAST_DAYS_CRON` | `0 1 0 * * *` | When requests and reservations whose days have passed are closed (also at every start); `-` turns it off |
| `WAITING_TURN` / `WAITING_CRON` | `24h` / `0 */10 * * * *` | How long the first in line can ask before anyone else, and when the waiting lists are looked through for turns that have ended (also at every start); `-` as the cron turns the latter off |
| `REMINDERS_CRON` | `0 0 8 * * *` | When the reminder job runs (Spring cron, server time zone); `-` turns it off |
| `WANTED_CLEANUP_CRON` | `0 45 3 * * *` | When "Does anyone have…?" questions past their date are deleted (nobody sees them from the day after anyway); `-` turns it off |
| `UNCONFIRMED_CLEANUP_CRON` / `UNCONFIRMED_DELETE_AFTER` / `UNCONFIRMED_WARNING_PERIOD` | `0 30 3 * * *` / `30d` / `7d` | When the unconfirmed-account job runs (`-` turns it off), how long after sign-up an unused unconfirmed account is deleted, and how long before that it is warned (must be shorter) |

To use PostgreSQL and a local mail catcher (needs Docker):

```bash
docker compose up -d
```

Then set the variables from [.env.example](.env.example) and run the app as above. Never commit a real `.env`.

## Deploy

The `Dockerfile` builds one container (with an official Maven image pinned by digest, so the build doesn't download Maven) that runs with the `prod` profile. That profile refuses to start without a PostgreSQL database, a mail server (or, with `MAIL_TRANSPORT=http`, a `RESEND_API_KEY`), an `https://` `BASE_URL` and `UNSUBSCRIBE_SECRET`, listing everything that's missing at once; it also makes the session cookie `Secure`, reads the client IP from a private-network proxy's `X-Forwarded-For`, and stops waiting for an unreachable mail server after 10 seconds. CI builds the image on every pull request and runs it against PostgreSQL and Mailpit ([scripts/container-smoke.sh](scripts/container-smoke.sh)).

[docs/DEPLOY.md](docs/DEPLOY.md) walks through a free setup: Render (from [render.yaml](render.yaml)), a Neon database and either an SMTP provider or Resend's HTTP API (`MAIL_TRANSPORT=http`, for when Render's free plan blocks the SMTP ports), including the free plan's limits (the instance sleeps, so a daily job can be skipped).

## Tests

```bash
./mvnw test
```

The HTTP tests extend `WebTest`. It deliberately has **no test transaction**: each request commits on its own like in production, and the tables are emptied after every test. A transactional test would keep the Hibernate session open for the whole request and hide lazy-loading bugs. `WebTest` also fails if a migration adds a table it doesn't clean.

- `LanguageTests`: English by default (even on a Czech server), a Czech browser getting Czech pages, the best supported language from `Accept-Language`, the switcher's cookie winning over the browser, unknown languages ignored, translated form errors, texts with arguments and apostrophes, and a translated 404 page.
- `CzechPagesTests`: My things, the item form, a group page (member and owner, with a Czech invite date), Loans and Settings in Czech, and the messages after an action (successes and rule errors from the service and from the `Loan` entity) in the page's language.
- `LanguageResolverTest` and `MessagesConsistencyTest` (no Spring): header parsing, only supported languages accepted, dates in both languages; both files have the same keys and the same `{0}` arguments; every category, loan status and email list has a text in both; every page template sets `<html lang>` from the page language.
- `RegistrationTests`: sign-up, validation, duplicate emails, CSRF and login.
- `IsbnTest`: ISBN-10 and ISBN-13 check digits (including `X`), hyphens and spaces, ISBN-10 to ISBN-13, and what's rejected (parameterized, no Spring).
- `BookCoversTest`: cover URLs from valid ISBNs only, ISBN-10 normalised, an empty base URL turning covers off (no Spring).
- `BookCoverPagesTests`: covers off by default, shown only to viewers who turned them on and only for books with an ISBN, on the group page and My things, and the Settings checkbox in English and Czech.
- `BookInfoTest`: how a found book becomes an item name and description, and cutting it to the form's limits.
- `OpenLibraryClientTest`: the HTTP side against `MockRestServiceServer`: the URLs and `User-Agent`, reading the edition and author JSON, 404 = not found, 500 = unavailable, a failing author skipped, and author keys from the response only used in a URL when they look like `/authors/OL…A` (at most 3).
- `IsbnLookupTests`: the lookup box on Add item over HTTP with a mocked `BookLookup` (found, unknown, invalid, unreachable), saving the ISBN as ISBN-13, rejecting a wrong one, and the edit page.
- `ItemControllerTests`: creating, editing and deleting items, and that another user can't see or change them.
- `ItemPhotoTests`: photos over HTTP: where they show, the headers, who gets them and who doesn't (strangers, after leaving the group, an item no longer offered, an old address), replacing, removing, deletion with the item and the account, the messages for bad files, and no picture data loaded by the lists.
- `PhotoConverterTest` (no Spring): scaling, all eight EXIF orientations, no metadata left, other formats refused, 3,000 randomly damaged files, huge dimensions in a small file, a PNG text that unpacks to 50 MB, and a progressive JPEG with thousands of scans.
- `ItemPhotoServerTests`: uploads to a running Tomcat, with its limits: the CSRF token in a multipart form, a file over the photo limit, one over the server's limit, a broken request, and slow uploads that don't hold up anyone else.
- `CompiledTemplatesTests`: pages look the same once Spring has compiled the templates' expressions.
- `CompressionTests`: a running Tomcat gzips pages and the stylesheet for browsers that accept it, and they unpack to the same content.
- `PhotoMemoryTest`: large see-through and 16-bit pictures converted in a JVM with an 85 MB heap, and the message when memory does run out.
- `MyThingsSearchTests`: text, category and state on My things, nonsense in the address, stable pages that keep the search, and the same number of queries for one item as for fifteen.
- `ItemHistoryTests`: an item's loan history: who, when, on time or days late (a minute after midnight is a day late), Czech plurals, the current loan, no unanswered or declined requests, a deleted borrower, 404 for the borrower, a stranger and a missing id, a login when logged out, pages of 20 with a stable order, odd page numbers, as many SQL statements for 20 loans as for one, names escaped, and links only for the owner.
- `LoanTest`: the loan state machine on its own, including every forbidden transition (parameterized), with no Spring or database.
- `LoanFlowTests`: the whole loan flow over HTTP, who may do what, due-date limits, one person at a time, overdue display, and no deleting lent-out items. (See PROGRESS.md for the bug that led to `WebTest`.)
- `LoanReminderTests`: the reminder job against the database with a mocked `JavaMailSender`: the "due tomorrow" email and its text, no second email on the same day, overdue on the first day and then weekly, the owner's one-off overdue notice, the owner getting the due-tomorrow and weekly overdue reminders for loans to someone outside the app (and a failed one retried), users who turned emails off, nothing for returned loans or requests, a failed email retried without blocking the others, and no header injection through item names.
- `RequestEmailTests`: borrow-request emails over HTTP with a mocked `JavaMailSender`: the owner's email with the message (and without one), a message can't add lines, the borrower's email on approve (with the date) and decline, Czech texts, the owner's email on withdrawing (in their language) and none when they never got the request email (emails off at the time, or the mail server down) or have turned these off since, the record of the owner's email kept when the request is answered, nothing on a refused request, nobody emailed who turned these off or hasn't confirmed their address, and a mail server that is down doesn't undo the request.
- `OutsideLoanTests`: lending to someone outside the app over HTTP: the form on My things, name clean-up, how it shows on My things, Loans and the group page (members don't see the name), returning and lending again, input limits, one active loan per item, owner-only (404), the database's "exactly one borrower" checks, and earlier names suggested (per owner) and reused with their spelling.
- `UnsubscribeLinksTest`: the signed links on their own: accepted for the right user and list only, another secret or a cut-off signature rejected, malformed parameters (parameterized), too short a secret refused at startup, and a random secret per run.
- `ResendMailSenderTest` (no Spring, never calls Resend): the exact JSON body, bearer key and `List-Unsubscribe` headers sent to a `MockRestServiceServer` (no headers on a password reset), a 401/422/500 answer becoming a `MailSendException` with the status and the provider's message (never the key), and, against a local `com.sun.net.httpserver`, UTF-8 on the wire, a provider that doesn't answer timing out, and an unreachable one. `HttpMailTransportTests`: the whole app with `MAIL_TRANSPORT=http` against that fake (even with an SMTP host set): the sign-up confirmation goes to the API, a notification keeps its unsubscribe headers, and a refused email doesn't stop the sign-up. `MailerTest`: an unknown `MAIL_TRANSPORT` stops the app.
- `ProductionCheckTest` (no Spring): the `prod` profile's startup check refuses an H2 database (file or memory), no mail server, a `BASE_URL` that isn't `https://` (any case), a blank `UNSUBSCRIBE_SECRET`, and names all four at once; with `MAIL_TRANSPORT=http` it asks for `RESEND_API_KEY` instead of a mail server, and refuses an unknown transport; it runs only with the `prod` profile, as a listener on the prepared environment (before any bean, so no database is touched).
- `UnsubscribeTests`: the link over HTTP, logged out: GET only asks, the button turns off just that list, the mail provider's one-click POST works without a CSRF token and can be repeated, forged links and deleted accounts get 404, and other POSTs still need a CSRF token.
- `PasswordResetTests`: the whole reset over HTTP with a mocked `Mailer`: the emailed link sets a new password (the old one stops working), a link works once, an unknown email gets the same answer and no email, a newer link replaces the older one, expired links, only the hash stored, password rules with the link still usable afterwards, malformed tokens, 3 requests an hour, a failed email looking the same (and rolled back), a reset ending a login pause, and CSRF.
- `EmailVerificationTests`: sign-up emails a link that confirms the address (opening it alone doesn't), the email's text, a logged-in user going back to Settings, a link working once, broken/expired links, only the hash stored, the banner until confirmed, a newer link replacing the older, 3 resends an hour, no links once confirmed, a failing mail server still creating the account (and leaving no token), and login + CSRF on resend. `LoanReminderTests` checks that unconfirmed borrowers and owners get no emails, and `PasswordResetTests` that a reset confirms the address.
- `UnconfirmedAccountCleanupTests`: the job run at chosen times: warned on day 23 (once, with the dates and a working link), kept until day 30, then deleted with its tokens; the link in the warning keeps the account; a job that was off still gives the whole week; confirmed accounts and accounts with an item, a group or a borrowed loan are never touched; a warned account that gets used loses the warning and is warned again later; a failed email is retried and blocks the deletion; Czech warnings; the settings check; and the deletion date in the banner and Settings (English and Czech), the same as the email's, gone as soon as the account is used or confirmed.
- `AccountDeletionTests`: deleting removes the account, its things, requests and the groups it was alone in while another member's things and group stay; both sessions end and the login fails; a wrong password deletes nothing and five count like failed logins; an owned group with members and an unreturned loan either way block it (listed on Settings, refused on the post), a loan to an outsider doesn't; English and Czech texts.
- `DeletedBorrowerTests`: a returned loan staying after its borrower deletes their account: the label in English and Czech, every column of the row checked (a new column fails the test until someone decides about it), only returned loans kept, other people's loans untouched, not mistaken for a loan outside the app, failed emails not logging the address or user id next to the loan, and what Settings promises.
  Also people who leave while a job is still sending: no reminder, owner's notice or lapse email about them, and nothing written back into the row.
- `DeletedBorrowerMigrationTest`: V21 on a database that has loans in every status: they stay as they were, and the database refuses a deleted borrower with a name, message or user. `PostgresMigrationTest` runs the same check on PostgreSQL.
- `DeletedAccountEmailTests`: who hears about a deleted account's open requests, over HTTP with a mocked `JavaMailSender`: the owner, the borrower, or one email for both roles, in English and Czech; never the address or message of the person who left; nothing for answered requests, a refused deletion or people the request-email rules leave out; an error for one person neither undoes the deletion nor stops the next email, and a mail server that hangs doesn't hold up the page.
- `RememberedLoginTests`: a small browser (cookies, session, the CSRF token read from each page) goes through server and browser restarts: who stays logged in, forms in two tabs sent afterwards, what the cookies allow, and everything that must end it (log out, also from an old tab, 30 days, a password change or reset, log out everywhere else, someone else logging in, a deleted account), each time with a copy of the old cookie. `scripts/container-smoke.sh` restarts a real container.
- `AccountSecurityTests`: with real login sessions as "devices": a password change logs out the others but keeps this one (with a new session id), wrong current passwords change nothing and count like failed logins, the password rules, log out everywhere else, a reset logging out every device, a deleted account's session ending, a name change keeping the session, and login + CSRF on both forms.
- `LoginThrottleTest`: the sliding window with a test clock (no Spring): when the pause starts and ends, case-insensitive emails, one IP and many accounts, success clears the email but not the IP, the longer of two waits, purging old entries, and very long emails.
- `LoginRateLimitTests`: the limits over HTTP: the 5th wrong password pauses the email (even the right password, from any IP), unknown emails are paused the same way, a success forgets typos, one IP guessing at 30 accounts is paused, the login page explains the pause, and a missing CSRF token is still rejected first and not counted.
- `EmailLanguageTests`: sign-up on a Czech page stores Czech and sends a Czech confirmation (an English page, English), Settings shows and changes the email language (and keeps it when the field is missing), an unsupported language is refused, and a password reset email follows the account's language. `LoanReminderTests` checks Czech reminders, both languages for one overdue loan, "před 1 dnem" / "před 8 dny", and the owner's Czech reminders for outside loans.
- `SettingsTests`: the Settings page needs a login, shows all emails on for a new account, saves the name and unticked boxes (the request emails off and on again, and kept when an older page doesn't send the box), refreshes the name in the session, and refuses a blank name.
- `CalendarLinkTests` and `ICalendarTest`: what each side of a loan sees in the calendar, a returned loan leaving it, the language, replaced, turned-off and guessed links, login and CSRF for changing the link, an old settings save not bringing a replaced link back; escaping, line breaks in names, and folding long lines between characters.
- `ExtensionTests`: asking for more time over HTTP: nothing moves before the answer, the allowed dates, one open request, only the borrower asks and only the owner answers, an answer to a date that changed or has passed, a return in between, reminders, calendar and history after an accept, and the emails with their setting and language.
- `ReservationTests`: asking for days from the group page to giving the thing back, which days may be asked for and which overlap (both ends count), lending and more time ending before a reservation, either side calling it off, the emails and reminders and their settings, days that pass, a left group, a deleted account, who sees whose reservation, the calendar, Czech. `ReservationPostgresTest`: six approvals for overlapping days at the same moment on PostgreSQL, of which one passes; handing over against calling off; lending against reserving.
- `WaitingListTests`: requests closed by every way of giving a thing away, what their borrowers read and can press, turns one after another, who can ask during a turn, a failed email, a server that stopped in between, who may wait for what, nobody seeing who waits, and every way waiting ends. `DaysTest` compares the free-days arithmetic with counting day by day.
- `WaitingListModelTest` lends one tent among five people in 2,800 random steps (`LendingModel`) and checks after each: nobody has it on the same day as someone else, no open request is in vain, whoever's days are free has a turn or there is a reason, and at the end exactly one email per closed request and per turn. `WaitingListPostgresTest` does it with six threads at once on PostgreSQL, where none may deadlock, runs every two of 21 actions at the same moment (leaving, removal and deletions included), and migrates existing entries.
- The overlapping cases of more time and waiting (return and accept, two accepts, waiting behind a return, taking the item off the shelf) run on real locks in `PostgresMigrationTest`.
- `WantedItemTests`: "Does anyone have…?": who sees, answers and closes a question (outsiders get the same 404 as for one that doesn't exist), the limits, expiry, one item and one email for clicks at the same moment, and every way it ends. `WantedPostgresTest` overlaps answering, closing, leaving and deleting the account on real PostgreSQL locks.
- `ClosedMigrationConnectionTest`: loans can still be saved on H2 after the connection that ran the migrations is closed (V22).
- `LoanConstraintTests`: the database refuses two active loans for one item and duplicate open requests.
- `ItemFilterTest`: turning query parameters into a filter (trimming, cutting, unknown categories ignored) and escaping `%`, `_` and `\` for LIKE, with the text folded like the items' (no Spring).
- `SearchTextTest`: folding case and accents (Czech, French, Polish, German, Danish, Turkish dotted I, input typed as letter + combining mark), name and description kept apart, the worst case still fitting the column, and items keeping their search text in step on edit (no Spring).
- `CzechStemmerTest`: the forms of Czech nouns, adjectives and possessives meeting at one stem (with the k/c and h/z changes and the "e" that drops out), short words and words with digits left alone, and different words kept apart (no Spring).
- `SearchStemsMigrationTest`: the V16 Java migration filling `search_stems` for items that already exist, and the column being required afterwards.
- `SearchTextMigrationTest`: the V12 Java migration on its own H2 database that already has items: they get their search text, and the column is required afterwards.
- `SearchRankTest`: the order of search results: each ranking step (exact name, ISBN, name start, whole words, part of a word, word forms, description), whole-word boundaries, stable order within a step, and no reordering without typed text (no Spring).
- `TypoMatchTest`: the one-edit check (left out, added, changed, swapped; both directions), which typed words may be corrected (5+ letters, no digits), typos in another Czech word form, the words as one phrase in one line, name before description, and nothing for short searches or two edits (no Spring).
- `GroupSearchTests`: the group search against the database: the typo fallback only when nothing matches exactly (with the other filters still applied, and its note in English and Czech), closest matches first (Czech word forms included) and the "Closest matches first" note only for typed text, name and description ignoring case and accents (both ways), no match running from the name into the description, an edited item found by its new text, a percent-encoded Czech search in the address bar, wildcards taken literally, ISBN in any format, category, "free right now" with a lent-out item, the "2 of 4" count, the form keeping its values, "nothing matches" vs an empty group, bad parameters ignored, and outsiders still getting 404.
- `LapsedRequestTests`: leaving closes the leaver's requests and the requests for their things (and the old request can't be approved), requests between people in another shared group stay open, agreed loans and withdrawn requests are left alone, removing and deleting close them too with the count in the message, the same thing can be asked for again after rejoining, and the Czech message and status.
- `LapseEmailTests`: who is emailed when a request lapses over HTTP with a mocked `JavaMailSender`: the owner when the borrower leaves, only the borrower when the owner removes them, both people when a third member removes one of them, only the others when the owner deletes the group, nobody when the owner never got the request email or the borrower turned these off, nobody when the two still share another group, Czech texts, and a mail server that is down doesn't undo the leave; the digest: several requests make one email per person (as owner, as borrower, or both after a delete, with the advice for each role), an owner emailed about only one of two requests gets the single-request email, someone who turned these off doesn't stop the others' email, Czech plurals for 2 and 5, and a mail failure for one person doesn't stop the next.
- `GroupManagementTests`: rename (with validation), removing a member (they lose access, the old invite link stops working, an agreed loan carries on), handing over (roles swap, the old owner can then leave), deleting only with the exact name typed (things are kept, the link dies), and 403 for members / 404 for outsiders on every owner action.
- `GroupTests`: creating groups, joining by link (including after logging in), expired, unknown and replaced links, owner-only invite management, outsiders getting 404, what the group page lists, and leaving.
- `DemoDataTests`, `DemoCheckTest`, `DemoOffTests`: the demo has a loan in every status with dates that follow today, and each login on the login page works; the app refuses to start with `demo` and `prod` together (either order, with every production setting given) or with the demo on a database that isn't in memory; a normal start has no users and no demo logins, and no demo component is loaded without the profile.
- `LendloopApplicationTests`: the app starts, migrations apply and the entities match the schema.
- `PostgresMigrationTest`: the same on real PostgreSQL through Testcontainers, plus the group (including the filtered and accent-free search), loan, reminder, password-reset, email-confirmation and unconfirmed-account queries and the loan constraints. It is **skipped without Docker** and always runs in CI ([GitHub Actions](.github/workflows/ci.yml)).

[workflow-guard](https://github.com/Gallileee/workflow-guard) checks the workflows themselves ([`workflow-guard.yml`](.github/workflows/workflow-guard.yml)) whenever one changes: unpinned actions, token permissions, template injection. Findings show up as annotations on the PR.

## Project structure

```
src/main/java/io/github/gallileee/lendloop/
  user/       account entity, sign-up and settings forms, validation and services, signed unsubscribe links
  security/   Spring Security config, the logged-in user, failed-login limits, password reset, email confirmation, unconfirmed-account cleanup
  mail/       Mailer: plain-text emails over SMTP, or Resend's HTTP API (ResendMailSender), logged when neither is set
  item/       items: entity, repository, service (ownership checks), controller
  book/       ISBN parsing and validation, Open Library lookup (BookLookup, OpenLibraryClient), cover links (BookCovers)
  group/      groups, membership, invite tokens, join flow
  loan/       loans: state machine (Loan), rules (LoanService), pages, reminder job and emails
  wanted/     "Does anyone have…?": questions to a group, answers, the email to the asker
  calendar/   the calendar link: iCalendar file of due dates (CalendarService, ICalendar)
  demo/       the demo profile: made-up data, logins on the login page, the startup check
  web/        home redirect, login page, top bar data, date formatting, page language
src/main/resources/
  db/migration/   Flyway SQL migrations
src/main/java/db/migration/  Flyway Java migrations (V12 fills the folded search text)
  templates/      Thymeleaf pages
  messages*.properties  page texts (English, Czech)
  static/css/     stylesheet
```

The code is organised by feature (`user`, `item`) rather than by layer, so everything about one feature sits together.

## Limitations

- Request emails go out in the request thread (except after an account deletion), so the page waits for the mail server, and a failed one isn't retried (the request is still on the Loans page).
- The email jobs check each loan or owner again right before sending. An email the mail server is already accepting at the moment the borrower returns the item or deletes their account still goes out.
- The log says only what kind of error stopped an email about a loan. The provider's full message (e.g. "domain not verified") is in the lines about sign-up, password-reset and email-change emails, which don't concern a loan.
- If the owner's overdue email fails, it isn't retried (retrying would remind the borrower twice).
- One-click unsubscribe also needs the mail to be DKIM-signed by the sending domain before Gmail and Yahoo show their button. That's set up on the mail server, not in the app.
- Unsubscribe links don't expire. The only thing one can do is turn an email off, which the user can undo in Settings.
- The reminder and daily request jobs assume one running instance of the app; two instances would both send.
- The daily request email goes out at one hour for everyone (server time); there is no per-person hour. An owner who turns it off while requests are waiting isn't emailed about those (they are still on the Loans page).
- Deleting an account takes its requests off other people's Loans pages. Open requests are announced by email only (an in-app notice would have to keep the name of someone who asked to be erased), so a person who isn't emailed (emails off or address unconfirmed, or an owner never emailed about the request) just sees it gone. A failed email isn't retried, and one still waiting when the app stops is lost.
- A returned loan of a deleted account keeps its dates, so an owner who remembers who had the drill in May still knows. Emails already sent and database backups keep the name too, and so do log lines written before V21 or by an app without a mail server (it logs whole emails). Loans of accounts deleted before V21 are gone.
- Anyone who has a calendar link can read it until it is replaced or turned off; logging out everywhere else turns it off, but changing the password doesn't. The calendar app decides how often it looks for changes (it is asked for every 6 hours, but some take a day), and it can only reach a server that is on the internet.
- "Today", due dates and the days in an item's history use the server's time zone. "Late" is counted to the moment the owner clicks *It's back*, so an owner who clicks late makes the borrower look late.
- While the first in line has a turn, the others in the group can't ask for those days, so a thing with a long line and slow readers can stay at home for days unless its owner lends it. A turn passes on only while the server runs. The email that someone else got a thing is sent once and not retried; *Loans* says the same.
- A question to a group is only on the group's page, so members see it when they next open it. Someone who has already listed the thing, or keeps it unlisted, can't point an answer at that item; *I have one* always adds a new one.
- Reservations are for people on LendLoop, once, and by whole days.
- The owner isn't emailed when a borrower withdraws a request for more time; it only leaves their Loans page.
- Only the owner can mark a loan as returned. If they forget, it stays lent out.
- A borrower outside the app is just a name, with no contact details, so their reminders go to the owner. Earlier names are suggested and a name typed in different case is merged, but a typo ("Granma") is still a new person.
- Invite tokens are stored in plain text so the owner can see the link again. Anyone with read access to the database could use a link until it expires.
- The invite expiry is shown in the server's time zone. Behind a reverse proxy, run with the `prod` profile so invite links use https (see [Deploy](#deploy)).
- Deleting a big group sends its lapse emails (one per person) one after another in the request thread, so the confirmation can take a few seconds with a slow mail server.
- Closing requests and answering one aren't locked against each other: an owner who approves a request in the same instant the borrower leaves can still lend it (no `@Version` column on loans).
- Sign-up says when an email is already registered, which reveals that the account exists. That's acceptable for an app between friends, but it should change before a public launch.
- Signing up with someone else's address still creates an account (it just never gets emails, and its password can't be reset without the inbox). Unused unconfirmed accounts are deleted after 30 days; one that has items or groups stays, still without emails.
- Without a mail server, the reset and confirmation emails (with their links) only goes to the log. That's meant for local runs; configure mail before others use the app.
- "Is there an account?" is hidden from the reset page's text, but not from its timing: sending an email takes longer than not sending one.
- Failed-login counts are kept in memory: a restart forgets them, and two app instances would each count separately.
- Someone who knows an email address can pause that person's logins for 15 minutes by failing on purpose. That's the usual trade-off of per-account limits. The pause is short, and failures while paused don't extend it.
- Czech texts avoid declining names ("Žádost odmítnuta (Sam).", "půjčuje Sam"), because a name typed by a user can't be put into the right grammatical case automatically.
- Group search is a substring match (`LIKE '%…%'`) on a folded copy of the name and description plus a light Czech stemmer, not full-text search, and it can't use an index. Typos are forgiven only as a fallback when nothing matches, only one per word of 5+ letters, and not in the last word while it's still being typed ("vrtac" with a typo); the fallback compares every lendable thing in Java. Results are ranked in Java after the query (fine while the group page isn't paged; paging would need the ranking in SQL). Letters that aren't a base letter plus an accent are folded only for a short list (ł, ø, đ, ß, æ, œ, ı). Fine for a group's few hundred things.
- ISBN lookup needs Open Library to be online, and its data is only as good as the catalogue (some editions have no author or an odd publisher name).
- Photos: one per item. Colour profiles are dropped, so photos in wide colour come out slightly paler. Progressive JPEGs work up to 10 megapixels. A browser keeps a photo for up to a day, also after its viewer leaves the group.
- The search on My things has no "closest first" order and doesn't forgive typos, unlike the group page's.
- Book covers are looked up by ISBN, which Open Library limits to 100 images per IP every 5 minutes; beyond that, covers show as placeholders for a while. Covers aren't cached by Lendloop (a proxy would hide the viewer's IP but makes the server fetch and store images).

## Roadmap

1. ~~Accounts and your own items~~ (done)
2. ~~**Groups and loans:** invite links, membership; ask to borrow, lend with a due date or decline, withdraw, mark returned~~ (done)
3. **Reminders and more:** ~~a daily job emails borrowers about due and overdue loans (Mailpit locally)~~ (done); ~~email settings and an overdue notice for the owner~~ (done); ~~record a loan to someone outside the app~~ (done); ~~fill in book details from an ISBN via Open Library~~ (done); ~~search and filter on the group page~~ (done); ~~one-click unsubscribe from emails (RFC 8058)~~ (done); ~~failed-login limits~~ (done); ~~password reset by email~~ (done); ~~change password, log out other sessions~~ (done); ~~email confirmation at sign-up~~ (done); ~~group management: rename, remove members, hand over, delete~~ (done); ~~Czech translation of all pages~~ (done); ~~Czech emails~~ (done); ~~accent-insensitive search~~ (done); ~~book covers (opt-in)~~ (done); ~~change email~~ (done); ~~delete unused unconfirmed accounts~~ (done); ~~borrow requests and answers by email~~ (done); ~~withdrawals by email~~ (done); ~~close requests when people stop sharing a group~~ (done); ~~lapsed requests by email~~ (done); ~~new requests in one email a day (opt-in)~~ (done); ~~ready to deploy: container image, prod profile, Render Blueprint~~ (done); ~~delete your own account~~ (done); ~~keep returned loans when a borrower deletes their account~~ (done); ~~an item's loan history~~ (done); ~~ask for more time~~ (done); ~~hear when a lent-out thing is back~~ (done); a live instance next.
4. Later: photos, installable PWA. ~~iCal feed of due dates~~ (done)

The detailed progress log is in [PROGRESS.md](PROGRESS.md).

## License

[MIT](LICENSE)
