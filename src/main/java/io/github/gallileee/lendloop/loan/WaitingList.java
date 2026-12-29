package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemGoneListener;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.Dates;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// The line for things that are taken: "as soon as it is free", or certain days.
//
// When the days of someone waiting get free, the first in line has a turn (lendloop.waiting.turn, a day):
// they are emailed (WaitingTurns), and until it ends nobody else in the owner's groups can ask for those
// days. It is no hold against the owner, who lends to whom they like; whoever's turn that ends keeps their
// place. A turn nobody used ends the wait, and the next in line has theirs. Turns for days that don't
// overlap don't wait for each other.
//
// A request that can't be met any more, because the owner gave the thing or those days to someone else,
// closes as TAKEN and goes in the line, at the place of when it was made (thingTaken).
//
// Nobody is shown who is waiting, not even the owner, and nobody waiting is told who got the thing.
//
// Everything about an item's line happens with the item's row locked. Whatever may free some days only
// publishes a Review; the turns are given in a transaction of their own after the commit, so no change of
// a loan needs more locks for it. A regular run (WaitingTurns) covers what a stopped server missed.
@Service
public class WaitingList implements ItemGoneListener {

	// How many different days one person can wait for of one thing.
	static final int MAX_PER_ITEM = 5;
	private static final int FREE_DAYS_SHOWN = 3;
	// After a failed email.
	private static final Duration RETRY = Duration.ofHours(1);
	// How long sending one email can take; after that whoever claimed it is gone.
	private static final Duration SENDING = Duration.ofMinutes(10);
	// Requests older than this that were already impossible close without an email.
	private static final Duration NEWS = Duration.ofDays(30);

	private final WaitingRepository waiting;
	private final LoanRepository loans;
	private final ItemRepository items;
	private final AppUserRepository users;
	private final GroupMemberRepository members;
	private final Clock clock;
	private final Dates dates;
	private final Duration turn;
	private final ApplicationEventPublisher events;

	WaitingList(WaitingRepository waiting, LoanRepository loans, ItemRepository items, AppUserRepository users,
			GroupMemberRepository members, Clock clock, Dates dates, @Value("${lendloop.waiting.turn}") Duration turn,
			ApplicationEventPublisher events) {
		this.waiting = waiting;
		this.loans = loans;
		this.items = items;
		this.users = users;
		this.members = members;
		this.clock = clock;
		this.dates = dates;
		this.turn = turn;
		this.events = events;
	}

	// Some days of these items may be free now.
	record Review(Collection<Long> itemIds) {
	}

	// Requests that can't be met any more, and entries whose turn ended because the owner lent it to
	// someone else.
	record Taken(List<Long> loanIds, List<Long> waitingIds) {
	}

	// Things of one owner that nobody can wait for any more, by who did. It carries the names, because the
	// thing or its owner may be deleted by the time it is handled.
	record Gone(String ownerName, Map<Long, List<String>> itemNames) {
	}

	public enum State {
		// It is free, and nobody else can ask before them.
		TURN,
		// It is free for them as for anyone. They had no turn, because we can't email them.
		FREE,
		WAITING
	}

	// One entry as its person sees it on the Loans page. `free`: the days near theirs that nobody has;
	// `other`: as many days as they wanted, the nearest that are free, or null. `asked`: they have another
	// open request for the thing, and only one is possible. `behind`: it is free, but someone waited longer.
	// `overdue`: it should be back already, so nobody knows which days are free next.
	public record Entry(Waiting waiting, State state, List<Days> free, Days other, boolean asked, boolean behind,
			boolean overdue) {

		public boolean isTurn() {
			return state == State.TURN;
		}

		public boolean isFree() {
			return state != State.WAITING;
		}
	}

	// What a list of things looks like to one user: which they wait for, and which are free now but only for
	// whoever is first in line.
	public record GroupState(Map<Long, List<Waiting>> mine, Set<Long> othersFirst, Set<Long> myTurn) {

		public boolean isWaitingForNow(Long itemId) {
			return mine.getOrDefault(itemId, List.of()).stream().anyMatch(w -> !w.isForDays());
		}

		public List<Waiting> days(Long itemId) {
			return mine.getOrDefault(itemId, List.of()).stream().filter(Waiting::isForDays).toList();
		}

		public boolean isOthersFirst(Long itemId) {
			return othersFirst.contains(itemId);
		}

		public boolean isMyTurn(Long itemId) {
			return myTurn.contains(itemId);
		}
	}

	// Without days: for as soon as it is free. Asking twice keeps the one entry.
	@Transactional
	public Item join(Long itemId, Long userId, LocalDate from, LocalDate until) {
		// Like a request: leaving a group waits for this, or this sees that they left.
		lockWithOwner(itemId, userId);
		// Locked, so the entry can't slip in behind a review that is just being done and wait for nothing, or
		// behind its owner taking it off the shelf.
		Item item = items.findAndLock(itemId)
			.filter(Item::isAvailable)
			.filter(i -> i.getOwner().getId().equals(userId) || members.shareAGroup(userId, i.getOwner().getId()))
			// The same answer whatever the reason: don't reveal things the user can't see.
			.orElseThrow(() -> new LoanRuleException("loan.rule.noSuchItem"));
		if (item.getOwner().getId().equals(userId)) {
			throw new LoanRuleException("loan.rule.ownItem");
		}
		LocalDate today = dates.today();
		Days days = from == null && until == null ? null : LoanService.validDays(from, until, today);
		AppUser user = users.findById(userId).orElseThrow(() -> new LoanRuleException("loan.rule.noSuchItem"));
		Waiting entry = new Waiting(item, user, days, clock.instant());
		List<Loan> taking = loans.findTaking(List.of(itemId));
		Days needed = entry.needed(today);
		if (taking.stream().anyMatch(l -> l.isBorrowedBy(userId) && l.takes(needed.from(), needed.until(), today))) {
			throw new LoanRuleException(days == null ? "waiting.rule.youHaveIt" : "waiting.rule.yourDays");
		}
		List<Waiting> line = waiting.findLine(List.of(itemId));
		if (entry.isFree(taking, today) && !othersFirst(line, taking, userId, entry.wanted(today))) {
			throw new LoanRuleException(days == null ? "waiting.rule.atHome" : "waiting.rule.daysFree");
		}
		// The email is how they'd hear, so say it now instead of never writing.
		if (!user.isEmailVerified()) {
			throw new LoanRuleException("waiting.rule.unconfirmed");
		}
		if (!user.mayBeEmailed(EmailList.REQUESTS)) {
			throw new LoanRuleException("waiting.rule.emailsOff");
		}
		List<Waiting> mine = line.stream().filter(w -> w.getUser().getId().equals(userId)).toList();
		if (mine.stream().noneMatch(w -> w.wantsSameDaysAs(entry))) {
			if (mine.size() >= MAX_PER_ITEM) {
				throw new LoanRuleException("waiting.rule.tooMany", MAX_PER_ITEM);
			}
			waiting.saveAndFlush(entry);
		}
		return item;
	}

	// Both people by id, before anything is read of what they share.
	void lockWithOwner(Long itemId, Long userId) {
		Stream.concat(items.findOwnerId(itemId).stream(), Stream.of(userId)).distinct().sorted().forEach(id -> {
			if (users.findAndLock(id).isEmpty()) {
				throw new LoanRuleException("loan.rule.noSuchItem");
			}
		});
	}

	// Someone else's entry, or one that is gone, simply isn't there.
	@Transactional
	public void leave(Long waitingId, Long userId) {
		Long itemId = waiting.findItemId(waitingId).orElse(null);
		if (waiting.deleteOwn(waitingId, userId) > 0) {
			review(List.of(itemId));
		}
	}

	// The same from a group's page, for "as soon as it is free".
	@Transactional
	public void leaveForNow(Long itemId, Long userId) {
		if (waiting.deleteForNow(itemId, userId) > 0) {
			review(List.of(itemId));
		}
	}

	// Of its own person only.
	@Transactional(readOnly = true)
	Waiting mine(Long waitingId, Long userId) {
		return waiting.findWithParties(waitingId)
			.filter(w -> w.getUser().getId().equals(userId))
			.orElseThrow(() -> new LoanRuleException("waiting.rule.gone"));
	}

	// Whether the email would be sent. Someone already waiting may have turned these emails off since.
	@Transactional(readOnly = true)
	public boolean canTell(Long userId) {
		return users.findById(userId).filter(u -> u.mayBeEmailed(EmailList.REQUESTS)).isPresent();
	}

	@Transactional(readOnly = true)
	public long turnsOf(Long userId) {
		return waiting.countTurns(userId, clock.instant());
	}

	@Transactional(readOnly = true)
	public List<Entry> entriesOf(Long userId) {
		LocalDate today = dates.today();
		List<Waiting> mine = waiting.findByUser(userId).stream().filter(w -> !w.isPast(today)).toList();
		if (mine.isEmpty()) {
			return List.of();
		}
		Set<Long> itemIds = mine.stream().map(w -> w.getItem().getId()).collect(Collectors.toSet());
		Map<Long, List<Loan>> taking = byItem(loans.findTaking(itemIds));
		Map<Long, List<Waiting>> lines = lines(itemIds);
		Set<Long> requested = new HashSet<>(loans.findItemIdsRequestedBy(userId));
		return mine.stream().map(w -> {
			Long itemId = w.getItem().getId();
			return entry(w, taking.getOrDefault(itemId, List.of()), lines.getOrDefault(itemId, List.of()),
					requested.contains(itemId));
		}).sorted(Comparator.comparing(Entry::state)).toList();
	}

	private Entry entry(Waiting w, List<Loan> taking, List<Waiting> line, boolean asked) {
		LocalDate today = dates.today();
		Long userId = w.getUser().getId();
		boolean free = w.isFree(taking, today);
		State state = !free ? State.WAITING
				: w.hasTurn(clock.instant()) ? State.TURN
				: othersFirst(line, taking, userId, w.wanted(today)) ? State.WAITING : State.FREE;
		if (state != State.WAITING) {
			return new Entry(w, state, List.of(), null, asked, false, false);
		}
		if (!w.isForDays() && taking.stream().anyMatch(l -> l.isOverdueOn(today))) {
			return new Entry(w, state, List.of(), null, asked, false, true);
		}
		List<Days> left = left(taking, line, userId);
		return new Entry(w, state, Days.around(left, w.wanted(today), FREE_DAYS_SHOWN), other(w, left), asked, free, false);
	}

	// The days nobody has, and that nobody else is first in line for.
	private List<Days> left(List<Loan> taking, List<Waiting> line, Long userId) {
		LocalDate today = dates.today();
		Instant now = clock.instant();
		List<Days> taken = Stream.concat(taking.stream().filter(l -> !l.takenUntil(today).isBefore(today))
			.map(l -> new Days(l.getStatus() == LoanStatus.ACTIVE ? today : l.getStartDate(), l.takenUntil(today))),
				line.stream()
					.filter(w -> !w.getUser().getId().equals(userId) && w.isFirst(now) && w.hasTurn(now) && !w.isPast(today))
					.map(w -> w.wanted(today)))
			.toList();
		return Days.free(taken, new Days(today, today.plusDays(LoanService.MAX_LOAN_DAYS)));
	}

	// Who wanted it as soon as possible is offered the first free days, even if they are few.
	private Days other(Waiting w, List<Days> left) {
		Days wanted = w.wanted(dates.today());
		if (w.isForDays()) {
			return Days.nearest(left, wanted).orElse(null);
		}
		return left.stream().findFirst().map(f -> f.span() <= wanted.span() ? f
				: new Days(f.from(), f.from().plusDays(wanted.span()))).orElse(null);
	}

	// What an email to someone in line says about other days. Empty if the entry is gone.
	record Outlook(Waiting waiting, List<Days> free, Days other) {
	}

	@Transactional(readOnly = true)
	Optional<Outlook> outlook(Long waitingId) {
		return waiting.findWithParties(waitingId).map(w -> {
			List<Long> itemId = List.of(w.getItem().getId());
			List<Days> left = left(loans.findTaking(itemId), waiting.findLine(itemId), w.getUser().getId());
			return new Outlook(w, Days.around(left, w.wanted(dates.today()), FREE_DAYS_SHOWN), other(w, left));
		});
	}

	@Transactional(readOnly = true)
	Optional<Long> entryInsteadOf(Loan request) {
		Waiting same = Waiting.insteadOf(request);
		return waiting.findLine(List.of(request.getItem().getId())).stream()
			.filter(w -> w.getUser().getId().equals(request.getBorrower().getId()) && w.wantsSameDaysAs(same))
			.map(Waiting::getId)
			.findFirst();
	}

	@Transactional(readOnly = true)
	public GroupState stateFor(LoanService.ItemLoanState state, Collection<Long> itemIds, Long userId) {
		if (itemIds.isEmpty()) {
			return new GroupState(Map.of(), Set.of(), Set.of());
		}
		LocalDate today = dates.today();
		Instant now = clock.instant();
		Map<Long, List<Waiting>> mine = new HashMap<>();
		Set<Long> othersFirst = new HashSet<>();
		Set<Long> myTurn = new HashSet<>();
		lines(itemIds).forEach((itemId, line) -> {
			if (othersFirst(line, state.taking(itemId), userId, Days.fromNow(today))) {
				othersFirst.add(itemId);
			}
			List<Waiting> own = line.stream()
				.filter(w -> w.getUser().getId().equals(userId) && !w.isPast(today))
				.toList();
			if (!own.isEmpty()) {
				mine.put(itemId, own);
			}
			if (own.stream().anyMatch(w -> w.hasTurn(now) && w.isFree(state.taking(itemId), today))) {
				myTurn.add(itemId);
			}
		});
		return new GroupState(mine, othersFirst, myTurn);
	}

	// A request for these days would jump the line: they are free, and someone else has a turn for them or is
	// about to get one. With the item locked.
	boolean isJumpingTheLine(Long itemId, Long userId, Days asked) {
		return othersFirst(waiting.findLine(List.of(itemId)), loans.findTaking(List.of(itemId)), userId, asked);
	}

	private boolean othersFirst(List<Waiting> line, List<Loan> taking, Long userId, Days asked) {
		LocalDate today = dates.today();
		Instant now = clock.instant();
		if (line.stream().anyMatch(w -> w.getUser().getId().equals(userId) && w.hasTurn(now) && !w.isPast(today)
				&& w.wanted(today).covers(asked))) {
			return false;
		}
		return line.stream()
			.filter(w -> !w.getUser().getId().equals(userId) && !w.isPast(today))
			.filter(w -> w.isFirst(now))
			.anyMatch(w -> w.wanted(today).overlaps(asked) && w.isFree(taking, today));
	}

	// MANDATORY: in the transaction that made the request. Whoever asks doesn't wait any more: for the days
	// they asked for, nor for a turn those are part of.
	@Transactional(propagation = Propagation.MANDATORY)
	void asked(Loan request) {
		LocalDate today = dates.today();
		Instant now = clock.instant();
		Days needed = Waiting.insteadOf(request).needed(today);
		remove(request.getItem().getId(), request.getBorrower().getId(),
				w -> w.needed(today).overlaps(needed) || (w.hasTurn(now) && w.wanted(today).covers(needed)));
	}

	private void remove(Long itemId, Long userId, Predicate<Waiting> which) {
		List<Long> ids = waiting.findLine(List.of(itemId)).stream()
			.filter(w -> w.getUser().getId().equals(userId) && !w.isPast(dates.today()))
			.filter(which)
			.map(Waiting::getId)
			.toList();
		if (!ids.isEmpty()) {
			waiting.deleteByIds(ids);
		}
	}

	// The owner just gave the item to someone, now or for certain days: every open request that can't be met
	// any more closes and goes in the line, and turns for those days end. Returns how many requests.
	//
	// MANDATORY: in the transaction that did it, after the flush, with the owner, the item's open loans and the
	// item locked.
	@Transactional(propagation = Propagation.MANDATORY)
	int thingTaken(Loan taker) {
		Item item = taker.getItem();
		LocalDate today = dates.today();
		Instant now = clock.instant();
		if (taker.getBorrower() != null) {
			remove(item.getId(), taker.getBorrower().getId(),
					w -> taker.takes(w.needed(today).from(), w.needed(today).until(), today));
		}
		List<Loan> taking = loans.findTaking(List.of(item.getId()));
		List<Long> closed = closeImpossible(item, taking).stream().map(Loan::getId).toList();
		List<Waiting> lostTurns = waiting.findLine(List.of(item.getId())).stream()
			.filter(w -> w.hasTurn(now) && !w.isFree(taking, today))
			.toList();
		if (!lostTurns.isEmpty()) {
			waiting.takeTurns(lostTurns.stream().map(Waiting::getId).toList());
		}
		// Whoever wasn't told yet that it was their turn needn't hear that it is over. If that email
		// is being sent right now, WaitingTurns finds out after it.
		List<Long> toTell = lostTurns.stream().filter(w -> w.getToldAt() != null).map(Waiting::getId).toList();
		if (!closed.isEmpty() || !toTell.isEmpty()) {
			events.publishEvent(new Taken(closed, toTell));
		}
		return closed.size();
	}

	// Closes every open request that these loans of other people are in the way of, and puts it in the line.
	private List<Loan> closeImpossible(Item item, List<Loan> taking) {
		LocalDate today = dates.today();
		Instant now = clock.instant();
		List<Waiting> line = waiting.findLine(List.of(item.getId()));
		List<Loan> closed = new ArrayList<>();
		List<Waiting> added = new ArrayList<>();
		for (Loan request : loans.findRequestsAndLock(item.getId())) {
			Long borrowerId = request.getBorrower().getId();
			Waiting instead = Waiting.insteadOf(request);
			// Their own loan isn't "someone else": the owner sees what it is about (LoanService.clashes).
			if (instead.isPast(today)
					|| instead.isFree(taking.stream().filter(l -> !l.isBorrowedBy(borrowerId)).toList(), today)) {
				continue;
			}
			request.markTaken(now);
			closed.add(request);
			// Each person has one open request per item, so `added` can't repeat one.
			if (item.isAvailable() && line.stream()
				.noneMatch(w -> w.getUser().getId().equals(borrowerId) && w.wantsSameDaysAs(instead))) {
				added.add(instead);
			}
		}
		waiting.saveAll(added);
		waiting.flush();
		return closed;
	}

	@Transactional(readOnly = true)
	List<Long> itemsWithImpossibleRequests() {
		return loans.findItemIdsWithImpossibleRequests(dates.today());
	}

	// The same without a new loan that caused it: requests from before there was a waiting list, and those for
	// "now" when a reservation begins. A thing that is just late closes nothing; it may be back any moment.
	@Transactional
	void closeImpossible(Long itemId) {
		Long ownerId = items.findOwnerId(itemId).orElse(null);
		if (ownerId == null || users.findAndLock(ownerId).isEmpty()) {
			return;
		}
		items.lockOpenLoans(itemId);
		Item item = items.findAndLock(itemId).orElse(null);
		if (item == null) {
			return;
		}
		LocalDate today = dates.today();
		Instant news = clock.instant().minus(NEWS);
		List<Long> toTell = closeImpossible(item, loans.findTaking(List.of(itemId)).stream()
			.filter(l -> !l.isOverdueOn(today))
			.toList()).stream().filter(l -> l.getRequestedAt().isAfter(news)).map(Loan::getId).toList();
		if (!toTell.isEmpty()) {
			events.publishEvent(new Taken(toTell, List.of()));
		}
	}

	// To be called in the transaction that may have freed some days of the items; turns are given after it.
	void review(Collection<Long> itemIds) {
		if (!itemIds.isEmpty()) {
			events.publishEvent(new Review(new TreeSet<>(itemIds)));
		}
	}

	@Transactional(readOnly = true)
	List<Long> itemsWaitedFor() {
		return waiting.findItemIds();
	}

	// Gives a turn to everyone in line for the item whose days are free, unless
	//   someone earlier in the line, or with a turn, is for overlapping days,
	//   someone has just asked for such days: the owner gets as long as a turn to answer them,
	//   we can't email them, or it has just failed.
	// Returns the entries whose turn has to be announced.
	@Transactional
	List<Long> giveTurns(Long itemId) {
		Item item = items.findAndLock(itemId).orElse(null);
		if (item == null) {
			return List.of();
		}
		LocalDate today = dates.today();
		Instant now = clock.instant();
		waiting.deleteStrangers(itemId);
		waiting.deleteOver(itemId, today, now);
		waiting.forgetUntoldTurns(itemId, now);
		if (!item.isAvailable()) {
			return List.of();
		}
		List<Waiting> line = waiting.findLine(List.of(itemId));
		if (line.isEmpty()) {
			return List.of();
		}
		List<Loan> taking = loans.findTaking(List.of(itemId));
		List<Loan> asked = loans.findRequestsSince(itemId, now.minus(turn));
		List<Days> spokenFor = new ArrayList<>();
		List<Long> toTell = new ArrayList<>();
		for (Waiting w : line) {
			if (w.hasTurn(now)) {
				spokenFor.add(w.wanted(today));
				if (w.getToldAt() == null) {
					toTell.add(w.getId());
				}
			}
		}
		for (Waiting w : line) {
			Days wanted = w.wanted(today);
			if (w.hasTurn(now) || w.isUnreachable(now.minus(RETRY)) || !w.canBeTold()
					|| !w.isFree(taking, today)) {
				continue;
			}
			boolean hasToWait = spokenFor.stream().anyMatch(wanted::overlaps) || asked.stream()
				.filter(l -> !l.isBorrowedBy(w.getUser().getId()))
				.map(l -> Waiting.insteadOf(l))
				.anyMatch(l -> !l.isPast(today) && l.wanted(today).overlaps(wanted));
			spokenFor.add(wanted);
			if (!hasToWait && waiting.giveTurn(w.getId(), now.plus(turn)) > 0) {
				toTell.add(w.getId());
			}
		}
		return toTell;
	}

	// Whoever gets true sends the email about this turn, and then says how it went.
	@Transactional
	boolean claimEmail(Long waitingId) {
		Instant now = clock.instant();
		return waiting.claimEmail(waitingId, now, now.minus(SENDING)) > 0;
	}

	// False if the turn ended while its email was being sent: then they have to hear that, too. With the item
	// locked, because whoever ends a turn (thingTaken) tells those who were told by then.
	@Transactional
	boolean told(Long waitingId) {
		waiting.findItemId(waitingId).ifPresent(items::findAndLock);
		return waiting.recordTold(waitingId, clock.instant()) > 0;
	}

	// The email couldn't be sent, so the next in line has the turn. This one keeps their place and is tried again
	// after a while, but until an email gets through nobody has to wait for them.
	@Transactional
	void couldNotTell(Long waitingId) {
		waiting.recordFailure(waitingId, clock.instant());
	}

	// MANDATORY: in the transaction that ended the memberships, after they are gone, with the people and then
	// their open loans locked. Locks the items whose line may be shorter now, together with `freed`, whose
	// loans have just ended, and moves those lines on afterwards.
	@Transactional(propagation = Propagation.MANDATORY)
	void membershipsEnded(Collection<Long> userIds, Collection<Long> freed) {
		Set<Long> changed = new TreeSet<>(freed);
		for (Long itemId : waiting.findItemIdsInvolving(userIds)) {
			if (items.findAndLock(itemId).isPresent() && waiting.deleteStrangers(itemId) > 0) {
				changed.add(itemId);
			}
		}
		review(changed);
	}

	// MANDATORY: in the transaction that deletes the account, before it does. What they had reserved, asked for
	// or waited for goes with the account and may be someone else's turn now; who waited for their things is
	// told that they are gone.
	@Transactional(propagation = Propagation.MANDATORY)
	public void accountIsBeingDeleted(Long userId) {
		Set<Long> freed = new HashSet<>(loans.findItemIdsOpenFor(userId));
		waiting.findByUser(userId).forEach(w -> freed.add(w.getItem().getId()));
		review(freed);
		Map<Long, Set<String>> names = new HashMap<>();
		waiting.findForThingsOf(userId).forEach(w -> names.computeIfAbsent(w.getUser().getId(), id -> new LinkedHashSet<>())
			.add(w.getItem().getName()));
		if (!names.isEmpty()) {
			events.publishEvent(new Gone(users.findById(userId).orElseThrow().getDisplayName(), names.entrySet().stream()
				.collect(Collectors.toMap(Map.Entry::getKey, e -> List.copyOf(e.getValue())))));
		}
	}

	// The item isn't lent any more, or is about to be deleted; its open loans and then its row are locked. Open
	// requests end with it: they are declined, or deleted with the item.
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public void itemGone(Item item, boolean deleted) {
		Set<Long> concerned = new LinkedHashSet<>(waiting.findUserIds(item.getId()));
		waiting.deleteByItemId(item.getId());
		concerned.addAll(loans.findRequesterIds(item.getId(), dates.today()));
		if (!deleted) {
			loans.declineRequests(item.getId(), clock.instant());
		}
		if (!concerned.isEmpty()) {
			events.publishEvent(new Gone(item.getOwner().getDisplayName(), concerned.stream()
				.collect(Collectors.toMap(id -> id, id -> List.of(item.getName())))));
		}
	}

	private Map<Long, List<Waiting>> lines(Collection<Long> itemIds) {
		return waiting.findLine(itemIds).stream().collect(Collectors.groupingBy(w -> w.getItem().getId()));
	}

	private static Map<Long, List<Loan>> byItem(List<Loan> loans) {
		return loans.stream().collect(Collectors.groupingBy(l -> l.getItem().getId()));
	}
}
