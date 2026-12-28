# Reserving a thing for certain days

Until now you could only ask for a thing now, and only while it was at home. "Can I have the tent from 10 to 20
July?" had no place, and a thing that was out couldn't be asked for at all. Now a request can be for days.

## Decisions

- **A reservation is a loan that hasn't started.** `loan` gets `start_date`, and the status `RESERVED` between
  `REQUESTED` and `ACTIVE`: the owner agreed, and nothing has changed hands. So the history, the emails, closing
  with a group and deleting an account stay one mechanism.
  `REQUESTED (with dates) -> RESERVED -> ACTIVE -> RETURNED`; `RESERVED -> CANCELLED` by either side;
  `REQUESTED / RESERVED -> EXPIRED` when the last day has passed; `LAPSED` as before.
- **Requests may overlap, reservations may not.** Several people can ask for the same days and the owner
  chooses. Both ends of a reservation are its days, so a thing that comes back on the 10th can be reserved from
  the 11th: whoever is late by an evening doesn't ruin someone's trip.
- **Everything that takes a thing for some time asks the same question:** approving, lending to someone outside
  the app, handing over and more time. `LoanService.whatTakes` answers it, with the item's row locked, so two
  approvals at once can't both pass. An overdue loan takes the thing until today: when it comes back isn't known.
  PostgreSQL could hold this in an exclusion constraint, but H2 (tests, demo) can't.
- **An approval on or after the first day lends the thing right away.** There is nothing left to wait for.
- **The owner says when it was handed over,** as they say when it is back. That can be earlier, if nobody has it.
- **Others see the days, not the person.** The group page says when a thing is taken; only its owner sees by whom.
- **Both hear about it the day before,** the owner also when the thing isn't back yet.
- **Calling a reservation off always emails the other side,** also an owner who was never emailed about the request:
  they agreed to it.
- **A thing with a reservation can't be deleted** until the reservation is called off.

Not now: reserving for someone outside the app, weekly repeats, a waiting list for days that are taken.
