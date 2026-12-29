# Nobody who asked for a thing is left in the dark

Several people can ask for the same thing or the same days, and the owner picks one. Until now the others heard
nothing: their requests stayed open, the owner had to decline each, and when the days got free again nobody was
told. "Tell me when it's back" emailed everyone at once, so whoever read their email first got the thing.

## Decisions

- **A request that can't be met any more closes by itself and goes on a waiting list.** It gets the status `TAKEN`
  ("went to someone else"), and its days, message and place (the time it was made) move to `waiting` (V28). So the
  owner has nothing to decline, and the state machine of a loan stays simple. It happens in the transaction that
  gives the thing away: agreeing, lending outside the app, handing over early, more time.
  A request for "now" stays open while the thing is still at home. A borrower's own loan doesn't close their request.
- **They are told what they can do:** in an email and on *Loans*, the nearest free days, the same number of other
  days with one press, or do nothing and stay in line. Never who got it.
- **One line for everything:** "as soon as it's free" or certain days, at most five per person and thing.
- **A turn is a day's head start, not a hold.** When the days get free, the first in line is emailed, and for 24 hours
  (`WAITING_TURN`) nobody else in the owner's groups can ask for them. The owner can still lend it to anyone; the turn
  then ends, the person is told and keeps their place. A turn "as soon as it's free" covers the next two weeks,
  so others can still reserve it for the summer.
- **An unused turn ends the wait** and the next one starts. The email says so. After someone asks, the owner has a day
  to answer before the next in line hears; a decline or a withdrawal moves the line at once.
- **Days that don't overlap don't wait for each other,** and someone whose days are only partly free blocks nobody.
- **No turn without an email.** Whoever turned the emails off (or can't be reached: the mail server refused it) keeps
  their place, but the turn goes to the next. They see "Free now" on *Loans*.
- **A sleeping server loses nobody's time.** The lists are looked through every ten minutes and at every start, and a
  turn is counted from when it is given. Meanwhile others can't jump the line: a request checks the line, not only
  the turns given. An email is claimed in the database before it is sent, so two runs never send it twice.
- **Ends of the line:** leaving the group (the next moves up), a deleted account (its turn and its days pass on), and a
  thing no longer lent, deleted, or whose owner left LendLoop: whoever asked or waited gets an email.
- **Nobody sees who waits, not even the owner.** Others read only "someone is first in line". Things of other groups
  answer like things that don't exist.

## Locks

User, loans by id, item, as before. New: whatever gives a thing away locks all its open loans, and requests for an
owner's things and whatever gives them away follow each other by the owner's row, so no request slips in between
and stays open for nothing. The line itself is only touched with the item's row locked, and turns are given in a
transaction of their own after the commit.

Not now: choosing how long a turn is per thing, showing the place in line, waiting on behalf of someone else.
