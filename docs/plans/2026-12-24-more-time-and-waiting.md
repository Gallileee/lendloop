# More time on a loan, and "Tell me when it's back"

Goal: two things people otherwise settle in a chat, where the app never hears about them: a borrower needs a few more days, and someone wants a thing that is out.

Acceptance criteria, more time:
- On *Loans*, a borrower proposes a later due date with an optional note. One open proposal per loan. They can withdraw it.
- Nothing changes until the owner accepts. Then the due date moves, and the reminders and the calendar link follow it. A declined proposal leaves the date alone and the borrower sees that on the loan.
- The new date is later than the current due date and later than today, at most a year from today.
- The owner answers the date they saw. If it was changed meanwhile, or the item came back, they are told so.
- The item's history says a due date was moved, and from when.

Acceptance criteria, waiting:
- On a group's page, a member asks to be told when a lent-out thing is back. They can take it back.
- When the owner marks it returned, everyone waiting gets one email, in the order they asked, and their entries are gone.
- An entry also goes when the two people stop sharing a group, or the item stops being lendable or is deleted, or an account is deleted.
- Nobody, the owner included, sees who is waiting. The email doesn't say who had the item.

Decisions:
- The proposal is three columns on `loan`, not a table: one open proposal per loan is then true by construction, and it disappears with the loan's return (a check enforces that), so nothing personal is left for account deletion to clear. `original_due_date` is the date first agreed.
- Answering, withdrawing, proposing and returning lock the loan's row first. Without that, an accept that overlaps a return would write the old status back.
- Joining the waiting list locks the loan, then the item, so an entry can't slip in behind a return or behind the item being taken off the shelf.
- Both kinds of email belong to the "borrow requests" switch. No fourth switch for a few emails.
- Everyone waiting is told at once. Holding the item for the first in line would need reservations and time limits.
