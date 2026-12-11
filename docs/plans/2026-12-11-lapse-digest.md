# Lapse digest Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When leaving, removing or deleting a group closes several requests, each person who is told about them gets one email that lists them all, instead of one email per request.

**Architecture:** `LapsedRequests` publishes one `RequestsLapsed` event per membership-end action, carrying the per-request `RequestEvent`s it published one by one so far (`LAPSED_TO_OWNER`, `LAPSED_TO_BORROWER`). `RequestEmails` handles it after commit: it applies the existing per-request checks (status still `LAPSED`, the owner's `wasOwnerEmailed()` for `followsUpOwnerEmail()`, the recipient's `mayBeEmailed(REQUESTS)`), groups what is left by recipient, and sends one email each: today's single-request email when one request is left, a digest from `ReminderMailer.writeLapseDigest` when there are more.

**Tech Stack:** Java 17, Spring Boot 4.1, JUnit 5 + MockMvc (`WebTest`), mocked `JavaMailSender`.

**Spec:** PROGRESS.md next step 3 and the 2026-12-10 entry's "Trade-offs and limits" (one email per lapsed request).

## Global Constraints

- One email per recipient per action (one leave, one remove, one delete), whatever their role on each request: in a deleted group the same person can be the borrower on one request and the owner on another.
- Each request in it still follows the old rules: the actor is never told, the owner only about requests they were emailed about, nobody who turned request emails off or hasn't confirmed their address.
- One request left after the checks: exactly today's email (subject and text), so the single case reads as before.
- Two or more: subject with the count (Czech plural 2-4 / 5+), a list of the requests (item, the other person), and the closing advice for each role that appears.
- Recipient's language. Czech keeps names in brackets, in the nominative. Names and items go through `Mailer.singleLine`.
- After commit, in a new transaction; a mail server that is down is only logged and doesn't undo the leave, and one failed recipient doesn't stop the others.

## Review Focus

- Sam leaves with requests for Alex's Catan and Alex's drill: Alex gets one email listing both.
- The group is deleted while Sam asked Alex for Catan and Alex asked Sam for the tent: Sam gets one email with a line in each role, and both closing sentences.
- Alex was emailed about one of Sam's two requests but not the other: Alex gets today's single-request email about the one.
- One recipient turned these emails off: the other still gets theirs.
- The mail server fails for the first recipient: the second is still emailed.

---

### Task 1: One event per action, one email per recipient

**Files:**
- Create: `loan/RequestsLapsed.java`
- Modify: `loan/LapsedRequests.java`, `loan/RequestEmails.java`, `loan/ReminderMailer.java`, `messages.properties`, `messages_cs.properties`
- Test: `loan/LapseEmailTests.java`

**Interfaces:**
- `record RequestsLapsed(List<RequestEvent> lapses)` (package-private).
- `RequestEmails.Lapse(Loan loan, RequestEvent.Kind kind)`; `ReminderMailer.writeLapseDigest(AppUser to, List<Lapse> lapses)` and `sendLapseDigest(...)`.
- Messages: `mail.lapsedDigest.subject` (`{0}` = count, `choice`), `.intro` (`{0}` = the list), `.ownerLine` / `.borrowerLine` (`{0}` other person, `{1}` item), `.ownerAdvice`, `.borrowerAdvice`.

- [ ] Write the failing tests: several requests to one owner (one email listing both), a digest with lines in both roles after a delete (count and both advice sentences), the owner emailed about only one of two (today's single text), mixed opt-out (one recipient off, the other still gets the digest), Czech digest for 2 and for 5 (plural), and a mail failure for one recipient not stopping the next.
- [ ] Run `./mvnw test -Dtest=LapseEmailTests`. Expected: FAIL (several emails instead of one).
- [ ] Implement: `LapsedRequests` collects the events and publishes one `RequestsLapsed` (none when empty); `RequestEmails.sendLapses` filters, groups by recipient (in request order), sends; `ReminderMailer` writes the digest.
- [ ] Run `./mvnw test`. Expected: all green, the existing nine `LapseEmailTests` unchanged.
- [ ] Mutation check with a script and a backup copy.
- [ ] Commit.

### Task 2: Docs

- [ ] README: the feature line and the `LapseEmailTests` line; PROGRESS.md entry; next step 3 reworded (the lapse part is done, the daily digest of new requests is still open).
