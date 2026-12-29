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
- **No turn without an email, and whoever can't be reached blocks nobody.** Whoever turned the emails off, or whose
  address the mail server refused, keeps their place, but the turn goes to the next. They see "Free now" on *Loans*,
  are tried again every hour, and until an email gets through anyone can ask before them. So every "someone else is
  first" ends by itself, with a turn or with a failed email.
- **A sleeping server loses nobody's time.** The lists are looked through every ten minutes and at every start, and a
  turn is counted from when it is given. Meanwhile others can't jump the line: a request checks the line, not only
  the turns given. An email is claimed in the database before
  it is sent and recorded after, so two runs never send it twice. Only if the server stops in between is it sent again
  after ten minutes: better twice than never.
- **Ends of the line:** leaving the group (the next moves up), a deleted account (its turn and its days pass on), and a
  thing no longer lent, deleted, or whose owner left LendLoop: whoever asked or waited gets an email.
- **Turning off "Friends can ask to borrow it" declines the open requests** and tells whoever asked or waited; the form
  says so. A reservation stays, because the owner promised it.
- **Requests that were impossible before the upgrade** close at the first start (the regular check does it), and so do
  requests for "now" when a reservation begins. Their borrowers are emailed once, but not about requests older than 30
  days: that is old news, and *Loans* shows it. A thing that is only late closes nothing, it may be back any moment.
- **Nobody sees who waits, not even the owner.** Others read only "someone is first in line". Things of other groups
  answer like things that don't exist.

## Locks

User, loans by id, item, as before. New: whatever gives a thing away locks all its open loans, and requests for an
owner's things and whatever gives them away follow each other by the owner's row, so no request slips in between
and stays open for nothing. Leaving, removal and deleting a group lock the people first, then their loans, then the
items, and a request or a place in line locks both people, so neither can start behind someone's leave. An entry of
someone who no longer shares a group counts for nothing anywhere and is deleted by the next check. The line itself is only touched with the item's row locked, and turns are given in a
transaction of their own after the commit.

Not now: choosing how long a turn is per thing, showing the place in line, waiting on behalf of someone else.
