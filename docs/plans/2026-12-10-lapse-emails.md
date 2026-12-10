# Lapse emails Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** When an open borrow request lapses because its two people stop sharing a group, email the people who didn't cause it.

**Architecture:** `GroupService` tells `MembershipEndListener` who acted. `LapsedRequests` publishes a `RequestEvent` per recipient (two new `Kind`s), and the existing after-commit `RequestEmails` listener sends it. Follow-ups to the owner (withdrawal, lapse) go out only if the owner was emailed about the request.

**Tech Stack:** Java 21, Spring Boot, JUnit 5 + MockMvc (`WebTest`), mock `JavaMailSender`.

**Spec:** PROGRESS.md, next step 3 (first half), and the 2026-12-05 entry's "Trade-offs and limits".

## Global Constraints

- Who gets the email: both people on the request, except the person who acted (the leaver; the group owner who removed someone or deleted the group).
- The owner is emailed only if `loan.wasOwnerEmailed()` (same rule as withdrawals). The borrower made the request, so they know about it and are always emailed.
- Everyone must still pass `mayBeEmailed(EmailList.REQUESTS)` (opted in, confirmed address).
- Emails are in the recipient's language (English and Czech). Czech keeps names in brackets, in the nominative.
- A mail server that is down must not undo the leave, remove or delete.

## Review Focus

- The group owner removes Sam, who had asked to borrow the owner's Catan: the owner (the actor) gets no email, and Sam does.
- Deleting a group with requests in both directions: each request emails only the non-actor side.
- The owner turned off request emails before Sam asked, so they never heard of the request: no lapse email to the owner.
- The mail server is down: the leave still succeeds and shows its flash message.
- Two people who still share another group: nothing lapses, so nobody is emailed.

---

### Task 1: The listener knows who acted, and lapses publish events

**Files:**
- Modify: `group/MembershipEndListener.java`, `group/GroupService.java`, `loan/LapsedRequests.java`, `loan/RequestEvent.java`, `loan/RequestEmails.java`, `loan/ReminderMailer.java`, `messages.properties`, `messages_cs.properties`
- Test: `loan/LapseEmailTests.java` (new, a `WebTest` over HTTP like `RequestEmailTests`)

**Interfaces:**
- `int membershipsEnded(Collection<Long> userIds, Long actorId)`
- `RequestEvent.Kind.LAPSED_TO_OWNER(LAPSED)` and `LAPSED_TO_BORROWER(LAPSED)`. `toOwner()` is true for REQUESTED, WITHDRAWN and LAPSED_TO_OWNER. `followUp()` is true for WITHDRAWN and LAPSED_TO_OWNER, and those need `wasOwnerEmailed()`.

- [ ] Write the failing tests:
  - `theOwnerHearsWhenTheBorrowerLeaves` (to alex, subject "Sam's request for “Catan” was closed")
  - `theBorrowerHearsWhenTheOwnerRemovesThem`: only Sam gets an email (subject "Your request for “Catan” was closed"), Alex gets none
  - `deletingTheGroupEmailsOnlyTheOtherSide`
  - `anOwnerWhoWasntEmailedAboutTheRequestHearsNothing`
  - `stillSharingAGroupSendsNothing`
  - `czech`
  - `aMailServerThatIsDownDoesntUndoTheLeave`
- [ ] Run `./mvnw test -Dtest=LapseEmailTests`. Expected: compile failure or FAIL.
- [ ] Implement it: GroupService passes the actor (leave: userId; remove and delete: ownerId), LapsedRequests publishes the events, and RequestEmails replaces the WITHDRAWN check with `kind.followUp()`.
- [ ] Run `./mvnw test`. Expected: all green.
- [ ] Commit.

### Task 2: Docs

- [ ] Update the README's limitation line, add a PROGRESS.md entry, and drop the first half of next step 3.
