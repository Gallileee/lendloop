package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemNotFoundException;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// Who may do what with a loan. The Loan entity checks which status changes are possible;
// this service checks that the right person asks for them:
//   borrower: request (needs a shared group, a lendable item that isn't theirs), cancel
//   owner:    approve with a due date, decline, mark returned, lend to someone outside the app
//   borrower: ask for certain days; owner: agree (a reservation), hand the thing over; either: call it off
//   borrower: propose a later due date and take that back; owner: accept or decline it
// Anyone else gets LoanNotFoundException (404).
//
// Two writes that race (two requests at once, two approvals of the same item) are stopped by
// the unique constraints from V3__loans.sql. The repository flushes inside each method, so the
// violation surfaces here as a DataIntegrityViolationException and the controller reports it.
//
// Whatever takes an item for some days first locks the item's row and then asks whatTakes, so two
// reservations for the same days can't both pass. Locks are always taken in this order: a user, a loan,
// its item. Whoever takes one locks all the item's open loans first, by id, because the requests that can't be
// met any more are closed with it (WaitingList.thingTaken). Requests for an owner's things and whatever takes
// them follow each other by the owner's row, so no request slips in between and stays open for nothing.
//
// Everything that changes an existing loan locks its row first. A save
// writes every column, so otherwise an accept that overlaps a return would make the loan active
// again, and two clicks could both succeed.
//
// A new request, its answer and its withdrawal are published as a RequestEvent; RequestEmails
// tells the other side by email once the transaction has committed.
@Service
public class LoanService {

	static final int MAX_LOAN_DAYS = 365;
	static final int DEFAULT_LOAN_DAYS = 14;
	static final int DEFAULT_EXTENSION_DAYS = 7;
	static final int MAX_NAME_LENGTH = 60;
	static final int HISTORY_PAGE_SIZE = 20;

	// Every status that isn't open, so a new closing status shows up in the history by itself.
	private static final Set<LoanStatus> CLOSED = EnumSet.copyOf(
			EnumSet.allOf(LoanStatus.class).stream().filter(s -> !s.isOpen()).toList());

	private final LoanRepository loans;
	private final ItemRepository items;
	private final AppUserRepository users;
	private final GroupMemberRepository members;
	private final WaitingList waiting;
	private final Dates dates;
	private final Clock clock;
	private final ApplicationEventPublisher events;

	public LoanService(LoanRepository loans, ItemRepository items, AppUserRepository users,
			GroupMemberRepository members, WaitingList waiting, Dates dates, Clock clock, ApplicationEventPublisher events) {
		this.loans = loans;
		this.items = items;
		this.users = users;
		this.members = members;
		this.waiting = waiting;
		this.dates = dates;
		this.clock = clock;
		this.events = events;
	}

	// Everything the loans page shows, from the point of view of one user.
	public record Overview(List<Loan> incomingRequests, List<Loan> lentOut, List<Loan> borrowed,
			List<Loan> myRequests, List<Loan> promised, List<Loan> reserved, List<Loan> history) {

		// promised: my things that others have reserved; reserved: others' things that I have.

		// Borrowers of my things who asked for more time.
		public List<Loan> extensionRequests() {
			return lentOut.stream().filter(Loan::isExtensionOpen).toList();
		}
	}

	// Everything that has a due date now, from the point of view of one user.
	public record Active(List<Loan> borrowed, List<Loan> lentOut, List<Loan> promised, List<Loan> reserved) {
	}

	// One page of an item's loans; pages count from 1, also when there are no loans.
	public record ItemHistory(Item item, List<Loan> loans, long total, int page, int pages) {
	}

	// The dates a return-date input offers: today at the earliest, a suggestion, a year at most.
	public record DueDateRange(LocalDate min, LocalDate suggested, LocalDate max) {
	}

	// What a list of items looks like to one user: which are lent out (and to whom),
	// and which the user has already asked for. And which days are reserved, for whom.
	public record ItemLoanState(Map<Long, Loan> activeByItemId, Map<Long, List<Loan>> reservedByItemId,
			Set<Long> requestedByMe) {

		public List<Loan> reservations(Long itemId) {
			return reservedByItemId.getOrDefault(itemId, List.of());
		}

		List<Loan> taking(Long itemId) {
			return Stream.concat(Stream.ofNullable(activeLoan(itemId)), reservations(itemId).stream()).toList();
		}

		public boolean isOnLoan(Long itemId) {
			return activeByItemId.containsKey(itemId);
		}

		public Loan activeLoan(Long itemId) {
			return activeByItemId.get(itemId);
		}

		public boolean isRequestedByMe(Long itemId) {
			return requestedByMe.contains(itemId);
		}
	}

	@Transactional
	public Loan request(Long itemId, Long borrowerId, String message) {
		return request(itemId, borrowerId, message, null, null);
	}

	// With both days: a request for those, which is also possible while someone has the item. With
	// neither: for now.
	@Transactional
	public Loan request(Long itemId, Long borrowerId, String message, LocalDate from, LocalDate until) {
		// The owner is fetched with the item: the controller names them after the transaction ends.
		Item item = items.findWithOwnerById(itemId)
			.orElseThrow(() -> new LoanRuleException("loan.rule.noSuchItem"));
		Long ownerId = item.getOwner().getId();
		if (ownerId.equals(borrowerId)) {
			throw new LoanRuleException("loan.rule.ownItem");
		}
		if (!members.shareAGroup(borrowerId, ownerId)) {
			// Same answer as a missing item: don't reveal things outside the user's groups.
			throw new LoanRuleException("loan.rule.noSuchItem");
		}
		if (!item.isAvailable()) {
			throw new LoanRuleException("loan.rule.notLending");
		}
		boolean forDays = from != null || until != null;
		if (forDays) {
			validDays(from, until, dates.today());
		}
		// Asked again now that neither can leave the group or their account.
		waiting.lockWithOwner(itemId, borrowerId);
		if (!members.shareAGroup(borrowerId, ownerId)) {
			throw new LoanRuleException("loan.rule.noSuchItem");
		}
		expirePast(loans.findPastRequest(itemId, borrowerId, dates.today()));
		items.findAndLock(itemId);
		// Its owner may have taken it off the shelf, or deleted it, while this waited.
		if (!items.findAvailable(itemId).orElseThrow(() -> new LoanRuleException("loan.rule.noSuchItem"))) {
			throw new LoanRuleException("loan.rule.notLending");
		}
		if (forDays) {
			whatTakes(itemId, from, until, null).ifPresent(LoanService::refuseTakenDays);
		}
		else {
			whatTakes(itemId, dates.today(), dates.today(), null).ifPresent(by -> {
				if (by.getStatus() == LoanStatus.ACTIVE) {
					throw new LoanRuleException("loan.rule.someoneHasIt");
				}
				throw new LoanRuleException("loan.rule.reservedNow", by.getDueDate());
			});
		}
		if (loans.existsByItemIdAndBorrowerIdAndStatus(itemId, borrowerId, LoanStatus.REQUESTED)) {
			throw new LoanRuleException("loan.rule.alreadyAsked");
		}
		if (waiting.isJumpingTheLine(itemId, borrowerId, forDays ? new Days(from, until) : Days.fromNow(dates.today()))) {
			throw new LoanRuleException("waiting.rule.othersFirst");
		}
		String note = note(message);
		AppUser borrower = users.getReferenceById(borrowerId);
		Loan loan = loans.saveAndFlush(forDays ? new Loan(item, borrower, note, from, until, clock.instant())
				: new Loan(item, borrower, note, clock.instant()));
		waiting.asked(loan);
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.REQUESTED));
		return loan;
	}

	// From the waiting list, instead of going on waiting: for what they waited for, or, with both days, for
	// those. If it can't be asked for, they stay in the line.
	@Transactional
	public Loan requestInstead(Long waitingId, Long borrowerId, LocalDate from, LocalDate until) {
		Waiting entry = waiting.mine(waitingId, borrowerId);
		LocalDate today = dates.today();
		if (entry.isPast(today)) {
			throw new LoanRuleException("loan.rule.daysPassed");
		}
		boolean same = from == null && until == null;
		Days days = same && entry.isForDays() ? entry.needed(today) : null;
		Loan loan = request(entry.getItem().getId(), borrowerId, entry.getMessage(), days == null ? from : days.from(),
				days == null ? until : days.until());
		waiting.leave(waitingId, borrowerId);
		return loan;
	}

	// A request for days keeps them, whatever dueDate says: it becomes a reservation, or, from its first
	// day on, a loan right away.
	@Transactional
	public Loan approve(Long loanId, Long ownerId, LocalDate dueDate) {
		lockPeople(loanId, ownerId);
		lockWithOthers(loanId, ownerId);
		Loan loan = asOwner(loanId, ownerId);
		if (loan.getStatus() != LoanStatus.REQUESTED) {
			throw new LoanRuleException("loan.rule.alreadyAnswered");
		}
		items.findAndLock(loan.getItem().getId());
		if (loan.isForDays() && loan.getStartDate().isAfter(dates.today())) {
			whatTakes(loan.getItem().getId(), loan.getStartDate(), loan.getDueDate(), loanId)
				.ifPresent(LoanService::refuseTakenDays);
			loan.reserve(clock.instant());
			loans.flush();
			loan.setOthersInLine(waiting.thingTaken(loan));
			events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.RESERVED));
			return loan;
		}
		LocalDate until = loan.isForDays() ? loan.getDueDate() : dueDate;
		if (loan.isForDays() && until.isBefore(dates.today())) {
			throw new LoanRuleException("loan.rule.daysPassed");
		}
		requireValidDueDate(until);
		requireFreeFromNow(loan.getItem().getId(), until, loanId);
		loan.approve(until, clock.instant());
		loans.flush();
		loan.setOthersInLine(waiting.thingTaken(loan));
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.APPROVED));
		return loan;
	}

	// The owner gave a reserved thing to its borrower, on its first day or some other: earlier is fine if
	// nobody else has it or gets it before.
	@Transactional
	public Loan handOver(Long loanId, Long ownerId) {
		lockPeople(loanId, ownerId);
		lockWithOthers(loanId, ownerId);
		Loan loan = asOwner(loanId, ownerId);
		if (loan.getStatus() == LoanStatus.RESERVED) {
			if (loan.getDueDate().isBefore(dates.today())) {
				throw new LoanRuleException("loan.rule.daysPassed");
			}
			items.findAndLock(loan.getItem().getId());
			// They had it already and keep it: the earlier loan ends here.
			loans.findActiveAndLock(loan.getItem().getId())
				.filter(l -> l.isBorrowedBy(loan.getBorrower().getId()))
				.ifPresent(l -> {
					l.markReturned(clock.instant());
					loans.flush();
				});
			requireFreeFromNow(loan.getItem().getId(), loan.getDueDate(), loanId);
		}
		loan.handOver(clock.instant());
		loans.flush();
		loan.setOthersInLine(waiting.thingTaken(loan));
		return loan;
	}

	// Both people, by id. If the borrower is deleting their account right now, this waits until that is done.
	// The other way round, the deletion waits for this and then finds a loan that isn't back yet.
	private void lockPeople(Long loanId, Long ownerId) {
		loans.findBorrowerId(loanId, ownerId).ifPresent(borrowerId -> {
			boolean bothThere = Stream.of(borrowerId, ownerId).sorted().allMatch(id -> users.findAndLock(id).isPresent());
			// It was there a moment ago: deleted with an account, or with the thing.
			if (!bothThere || !loans.existsById(loanId)) {
				throw new LoanRuleException("loan.rule.gone");
			}
		});
	}

	// The owner can't lend it after all.
	@Transactional
	public Loan callOff(Long loanId, Long ownerId) {
		lock(loanId, ownerId);
		Loan loan = asOwner(loanId, ownerId);
		loan.callOff(clock.instant());
		loans.flush();
		waiting.review(List.of(loan.getItem().getId()));
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.CALLED_OFF));
		return loan;
	}

	// Closes the requests and reservations whose days are over (LoanReminderJob).
	@Transactional
	public int expirePast() {
		return expirePast(loans.findPast(dates.today()));
	}

	private int expirePast(Collection<Long> loanIds) {
		int expired = 0;
		for (Long loanId : loanIds) {
			Loan loan = loans.findAndLock(loanId).orElse(null);
			if (loan != null && (loan.getStatus() == LoanStatus.REQUESTED || loan.getStatus() == LoanStatus.RESERVED)) {
				loan.expire(clock.instant());
				loans.flush();
				waiting.review(List.of(loan.getItem().getId()));
				expired++;
			}
		}
		return expired;
	}

	// The owner hands an item to someone who isn't on Lendloop and notes their name. Works for
	// items that aren't shared with groups too: lending in person doesn't need a group.
	@Transactional
	public Loan lendToOutsider(Long itemId, Long ownerId, String borrowerName, LocalDate dueDate) {
		Item item = items.findByIdAndOwnerId(itemId, ownerId)
			.orElseThrow(() -> new ItemNotFoundException(itemId));
		// Line breaks and tabs become single spaces: the name ends up in email subjects too.
		String name = borrowerName == null ? "" : borrowerName.replaceAll("[\\s\\p{Cntrl}]+", " ").strip();
		if (name.isEmpty()) {
			throw new LoanRuleException("loan.rule.nameRequired");
		}
		if (name.length() > MAX_NAME_LENGTH) {
			throw new LoanRuleException("loan.rule.nameTooLong", MAX_NAME_LENGTH);
		}
		requireValidDueDate(dueDate);
		users.findAndLock(ownerId);
		items.lockOpenLoans(itemId);
		items.findAndLock(itemId);
		requireFreeFromNow(itemId, dueDate, null);
		// "grandma" after an earlier "Grandma" is the same person: keep the spelling already used.
		String known = loans.findOutsiderNamesOf(ownerId).stream()
			.filter(name::equalsIgnoreCase)
			.findFirst()
			.orElse(name);
		Loan loan = loans.saveAndFlush(Loan.toOutsider(item, known, dueDate, clock.instant()));
		loan.setOthersInLine(waiting.thingTaken(loan));
		return loan;
	}

	@Transactional
	public Loan decline(Long loanId, Long ownerId) {
		lock(loanId, ownerId);
		Loan loan = asOwner(loanId, ownerId);
		loan.decline(clock.instant());
		waiting.review(List.of(loan.getItem().getId()));
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.DECLINED));
		return loan;
	}

	// Also moves the line of those waiting for the item on. A proposed due date still open is simply dropped.
	@Transactional
	public Loan markReturned(Long loanId, Long ownerId) {
		lock(loanId, ownerId);
		Loan loan = asOwner(loanId, ownerId);
		loan.markReturned(clock.instant());
		loans.flush();
		waiting.review(List.of(loan.getItem().getId()));
		return loan;
	}

	// The borrower proposes a later due date; it only changes if the owner accepts.
	@Transactional
	public Loan askForExtension(Long loanId, Long borrowerId, LocalDate newDueDate, String message) {
		lock(loanId, borrowerId);
		Loan loan = asBorrower(loanId, borrowerId);
		String note = note(message);
		loan.askForExtension(newDueDate, note);
		DueDateRange allowed = extensionRange(loan);
		if (newDueDate == null || newDueDate.isBefore(allowed.min()) || newDueDate.isAfter(allowed.max())) {
			throw new LoanRuleException("loan.rule.extensionDate");
		}
		requireFreeForExtension(loan, newDueDate);
		loans.flush();
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.EXTENSION_ASKED));
		return loan;
	}

	// `shownDueDate` is the date the owner had in front of them: the borrower may have taken their
	// proposal back and made another one since.
	@Transactional
	public Loan acceptExtension(Long loanId, Long ownerId, LocalDate shownDueDate) {
		lockPeople(loanId, ownerId);
		lockWithOthers(loanId, ownerId);
		Loan loan = answeredExtension(loanId, ownerId, shownDueDate);
		// Nobody answered in time. Accepting now would only make the loan overdue from another day.
		if (loan.isExtensionOpen() && loan.getExtensionDueDate().isBefore(dates.today())) {
			throw new LoanRuleException("loan.rule.extensionPassed");
		}
		if (loan.isExtensionOpen()) {
			items.findAndLock(loan.getItem().getId());
			requireFreeForExtension(loan, loan.getExtensionDueDate());
		}
		loan.acceptExtension();
		loans.flush();
		loan.setOthersInLine(waiting.thingTaken(loan));
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.EXTENSION_ACCEPTED));
		return loan;
	}

	@Transactional
	public Loan declineExtension(Long loanId, Long ownerId, LocalDate shownDueDate) {
		Loan loan = answeredExtension(loanId, ownerId, shownDueDate);
		loan.declineExtension();
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.EXTENSION_DECLINED));
		return loan;
	}

	@Transactional
	public Loan withdrawExtension(Long loanId, Long borrowerId) {
		lock(loanId, borrowerId);
		Loan loan = asBorrower(loanId, borrowerId);
		loan.withdrawExtension();
		return loan;
	}

	private Loan answeredExtension(Long loanId, Long ownerId, LocalDate shownDueDate) {
		lock(loanId, ownerId);
		Loan loan = asOwner(loanId, ownerId);
		if (loan.isExtensionOpen() && !loan.getExtensionDueDate().equals(shownDueDate)) {
			throw new LoanRuleException("loan.rule.extensionChanged");
		}
		return loan;
	}

	@Transactional
	public Loan cancel(Long loanId, Long borrowerId) {
		lock(loanId, borrowerId);
		Loan loan = asBorrower(loanId, borrowerId);
		loan.cancel(clock.instant());
		loans.flush();
		waiting.review(List.of(loan.getItem().getId()));
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.WITHDRAWN));
		return loan;
	}

	// Before an account is deleted, in the same transaction: the loans it returned stay in the owners'
	// history with nothing left about who it was. Only what the history shows is kept: the item, the
	// due date (and the first one, if it was moved), and the days it was lent and returned. The exact times go too, because they could be
	// matched with an email or a server log. What isn't returned keeps its borrower, and so is
	// deleted with the account (on delete cascade). The database checks that no user, name or message
	// is left (V21).
	@Transactional(propagation = Propagation.MANDATORY)
	public void forgetBorrower(Long borrowerId) {
		for (Loan loan : loans.findReturnedBy(borrowerId)) {
			loans.forgetBorrower(loan.getId(), dates.startOfDay(loan.getDecidedAt()),
					dates.startOfDay(loan.getReturnedAt()));
		}
	}

	@Transactional(readOnly = true)
	public Overview overview(Long userId) {
		return new Overview(
				notPast(loans.findForOwner(userId, EnumSet.of(LoanStatus.REQUESTED))).stream()
					.sorted(Comparator.comparing(Loan::getRequestedAt).thenComparing(Loan::getId))
					.toList(),
				loans.findForOwner(userId, EnumSet.of(LoanStatus.ACTIVE)),
				loans.findForBorrower(userId, EnumSet.of(LoanStatus.ACTIVE)),
				notPast(loans.findForBorrower(userId, EnumSet.of(LoanStatus.REQUESTED))),
				byFirstDay(loans.findForOwner(userId, EnumSet.of(LoanStatus.RESERVED))),
				byFirstDay(loans.findForBorrower(userId, EnumSet.of(LoanStatus.RESERVED))),
				loans.findRecentClosed(userId, CLOSED));
	}

	@Transactional(readOnly = true)
	public Active activeOf(Long userId) {
		return new Active(loans.findForBorrower(userId, EnumSet.of(LoanStatus.ACTIVE)),
				loans.findForOwner(userId, EnumSet.of(LoanStatus.ACTIVE)),
				byFirstDay(loans.findForOwner(userId, EnumSet.of(LoanStatus.RESERVED))),
				byFirstDay(loans.findForBorrower(userId, EnumSet.of(LoanStatus.RESERVED))));
	}

	// Without those whose days are over: they are closed soon after midnight (LoanReminderJob).
	private List<Loan> notPast(List<Loan> requests) {
		LocalDate today = dates.today();
		return requests.stream().filter(l -> !l.isForDays() || !l.getDueDate().isBefore(today)).toList();
	}

	private List<Loan> byFirstDay(List<Loan> reservations) {
		return notPast(reservations).stream().sorted(Comparator.comparing(Loan::getStartDate).thenComparing(Loan::getId)).toList();
	}

	// For each open request, what already takes its days (or, for a request for now, the thing itself), if
	// anything: the owner can then only decline it. A request for more time is one for the days up to then.
	// For a reservation, what stops it from being handed over today; not an earlier loan to the same person.
	@Transactional(readOnly = true)
	public Map<Long, Loan> clashes(Collection<Loan> requests) {
		Map<Long, List<Loan>> taking = taking(requests.stream().map(l -> l.getItem().getId()).toList());
		LocalDate today = dates.today();
		Map<Long, Loan> clashes = new HashMap<>();
		for (Loan request : requests) {
			boolean handOver = request.getStatus() == LoanStatus.RESERVED;
			LocalDate from = !handOver && request.isForDays() && request.getStartDate().isAfter(today)
					? request.getStartDate() : today;
			LocalDate until = request.isExtensionOpen() ? request.getExtensionDueDate()
					: request.isForDays() ? request.getDueDate() : today;
			taking.getOrDefault(request.getItem().getId(), List.of()).stream()
				.filter(l -> !l.getId().equals(request.getId()) && l.takes(from, until, today))
				.filter(l -> !(handOver && l.getStatus() == LoanStatus.ACTIVE
						&& l.isBorrowedBy(request.getBorrower().getId())))
				.findFirst()
				.ifPresent(l -> clashes.put(request.getId(), l));
		}
		return clashes;
	}

	private Map<Long, List<Loan>> taking(Collection<Long> itemIds) {
		return itemIds.isEmpty() ? Map.of() : loans.findTaking(itemIds).stream()
			.collect(Collectors.groupingBy(l -> l.getItem().getId(), LinkedHashMap::new, Collectors.toList()));
	}

	// Who had this item and when, for its owner only: someone else's item is "not found", like one
	// that doesn't exist. A page outside the range shows the nearest one.
	@Transactional(readOnly = true)
	public ItemHistory historyOf(Long itemId, Long ownerId, int page) {
		Item item = items.findByIdAndOwnerId(itemId, ownerId)
			.orElseThrow(() -> new ItemNotFoundException(itemId));
		long total = loans.countLoansOfItem(itemId);
		int pages = (int) Math.max(1, (total + HISTORY_PAGE_SIZE - 1) / HISTORY_PAGE_SIZE);
		int shown = Math.min(Math.max(1, page), pages);
		return new ItemHistory(item, loans.findLoansOfItem(itemId, PageRequest.of(shown - 1, HISTORY_PAGE_SIZE)),
				total, shown, pages);
	}

	@Transactional(readOnly = true)
	public ItemLoanState stateFor(Collection<Item> shownItems, Long userId) {
		List<Long> itemIds = shownItems.stream().map(Item::getId).toList();
		if (itemIds.isEmpty()) {
			return new ItemLoanState(Map.of(), Map.of(), Set.of());
		}
		LocalDate today = dates.today();
		Map<Long, Loan> active = new HashMap<>();
		Map<Long, List<Loan>> reserved = new HashMap<>();
		for (Loan loan : loans.findTaking(itemIds)) {
			Long itemId = loan.getItem().getId();
			if (loan.getStatus() == LoanStatus.ACTIVE) {
				active.put(itemId, loan);
			}
			else if (!loan.getDueDate().isBefore(today)) {
				reserved.computeIfAbsent(itemId, id -> new ArrayList<>()).add(loan);
			}
		}
		Set<Long> requested = new HashSet<>(loans.findItemIdsRequestedBy(userId));
		requested.retainAll(itemIds);
		return new ItemLoanState(active, reserved, requested);
	}

	@Transactional(readOnly = true)
	public long openRequestsFor(Long ownerId) {
		return loans.countOpenRequestsFor(ownerId, dates.today());
	}

	// Suggestions for the "To whom" field, so the same person isn't typed differently each time.
	@Transactional(readOnly = true)
	public List<String> outsiderNamesOf(Long ownerId) {
		return loans.findOutsiderNamesOf(ownerId);
	}

	@Transactional(readOnly = true)
	public boolean isLentOut(Long itemId) {
		return loans.existsByItemIdAndStatus(itemId, LoanStatus.ACTIVE);
	}

	public DueDateRange dueDateRange() {
		LocalDate today = dates.today();
		return new DueDateRange(today, today.plusDays(DEFAULT_LOAN_DAYS), today.plusDays(MAX_LOAN_DAYS));
	}

	// The same for each of these items, which has to be back before its next reservation. An item that is
	// reserved from today on has none.
	@Transactional(readOnly = true)
	public Map<Long, DueDateRange> dueDateRanges(Collection<Long> itemIds) {
		Map<Long, List<Loan>> taking = taking(itemIds);
		Map<Long, DueDateRange> ranges = new HashMap<>();
		for (Long itemId : itemIds) {
			before(dueDateRange(), taking.getOrDefault(itemId, List.of()), null).ifPresent(r -> ranges.put(itemId, r));
		}
		return ranges;
	}

	// The days a request can be for: from the first on which nobody has the thing. If that isn't today, a
	// request has to say its days.
	public DueDateRange requestRange(ItemLoanState state, Long itemId) {
		LocalDate today = dates.today();
		Loan active = state.activeLoan(itemId);
		LocalDate first = active == null ? today : active.takenUntil(today).plusDays(1);
		for (Loan reserved : state.reservations(itemId)) { // by their first day, and they never overlap
			if (reserved.takes(first, first, today)) {
				first = reserved.getDueDate().plusDays(1);
			}
		}
		return new DueDateRange(first, first, today.plusDays(MAX_LOAN_DAYS));
	}

	// The dates a borrower can propose for each of these loans, by loan id. A loan already due a year
	// from now has none, and one whose item is reserved for the next day.
	@Transactional(readOnly = true)
	public Map<Long, DueDateRange> extensionRanges(Collection<Loan> borrowed) {
		Map<Long, List<Loan>> taking = taking(borrowed.stream().map(l -> l.getItem().getId()).toList());
		Map<Long, DueDateRange> ranges = new HashMap<>();
		for (Loan loan : borrowed) {
			before(extensionRange(loan), taking.getOrDefault(loan.getItem().getId(), List.of()), loan.getId())
				.ifPresent(r -> ranges.put(loan.getId(), r));
		}
		return ranges;
	}

	// The range cut off before the first reservation in it; empty if nothing is left.
	private Optional<DueDateRange> before(DueDateRange range, List<Loan> taking, Long exceptLoanId) {
		LocalDate today = dates.today();
		LocalDate max = taking.stream()
			.filter(l -> l.getStatus() == LoanStatus.RESERVED && !l.getId().equals(exceptLoanId))
			.filter(l -> !l.getDueDate().isBefore(today))
			.map(l -> l.getStartDate().minusDays(1))
			.min(Comparator.naturalOrder())
			.filter(m -> m.isBefore(range.max()))
			.orElse(range.max());
		if (range.min().isAfter(max)) {
			return Optional.empty();
		}
		return Optional.of(new DueDateRange(range.min(), range.suggested().isAfter(max) ? max : range.suggested(), max));
	}

	// What takes the item on one of these days, if anything. Only an answer with the item's row locked
	// holds until the end of the transaction.
	private Optional<Loan> whatTakes(Long itemId, LocalDate from, LocalDate until, Long exceptLoanId) {
		LocalDate today = dates.today();
		return loans.findTaking(List.of(itemId)).stream()
			.filter(l -> !l.getId().equals(exceptLoanId) && l.takes(from, until, today))
			.findFirst();
	}

	private static void refuseTakenDays(Loan by) {
		if (by.getStatus() == LoanStatus.ACTIVE) {
			throw new LoanRuleException("loan.rule.daysOut", by.getDueDate());
		}
		throw new LoanRuleException("loan.rule.daysTaken", by.getStartDate(), by.getDueDate());
	}

	// For a thing that changes hands now.
	private void requireFreeFromNow(Long itemId, LocalDate until, Long exceptLoanId) {
		whatTakes(itemId, dates.today(), until, exceptLoanId).ifPresent(by -> {
			if (by.getStatus() == LoanStatus.ACTIVE) {
				throw new LoanRuleException("loan.rule.alreadyLent");
			}
			throw new LoanRuleException("loan.rule.reservedFrom", by.getStartDate(), by.getDueDate());
		});
	}

	private void requireFreeForExtension(Loan loan, LocalDate until) {
		whatTakes(loan.getItem().getId(), dates.today(), until, loan.getId()).ifPresent(by -> {
			throw new LoanRuleException("loan.rule.extensionReserved", by.getStartDate());
		});
	}

	// Later than the current due date and than today, and like any due date at most a year away.
	private DueDateRange extensionRange(Loan loan) {
		LocalDate today = dates.today();
		LocalDate from = loan.getDueDate().isAfter(today) ? loan.getDueDate() : today;
		LocalDate max = today.plusDays(MAX_LOAN_DAYS);
		LocalDate week = from.plusDays(DEFAULT_EXTENSION_DAYS);
		return new DueDateRange(from.plusDays(1), week.isAfter(max) ? max : week, max);
	}

	private static String note(String message) {
		String note = message == null || message.isBlank() ? null : message.trim();
		if (note != null && note.length() > 300) {
			throw new LoanRuleException("loan.rule.messageTooLong", 300);
		}
		return note;
	}

	static Days validDays(LocalDate from, LocalDate until, LocalDate today) {
		if (from == null || until == null) {
			throw new LoanRuleException("loan.rule.bothDays");
		}
		if (from.isBefore(today) || until.isBefore(from) || until.isAfter(today.plusDays(MAX_LOAN_DAYS))) {
			throw new LoanRuleException("loan.rule.days");
		}
		return new Days(from, until);
	}

	private void requireValidDueDate(LocalDate dueDate) {
		LocalDate today = dates.today();
		if (dueDate == null || dueDate.isBefore(today) || dueDate.isAfter(today.plusDays(MAX_LOAN_DAYS))) {
			throw new LoanRuleException("loan.rule.dueDate");
		}
	}

	// The same with all the open loans of its item, for whatever may close others: in the order in which
	// deleting the item locks them.
	private void lockWithOthers(Long loanId, Long ownerId) {
		loans.findItemId(loanId, ownerId).ifPresent(itemId -> {
			items.lockOpenLoans(itemId);
			if (loans.findAndLock(loanId).isEmpty()) {
				throw new LoanRuleException("loan.rule.gone");
			}
		});
	}

	// The loan's row, before anything of it is read. If it was theirs a moment ago and is gone now, the other
	// person has just deleted their account; anything else that is missing is for asOwner and asBorrower.
	private void lock(Long loanId, Long userId) {
		boolean theirs = loans.concerns(loanId, userId);
		if (loans.findAndLock(loanId).isEmpty() && theirs) {
			throw new LoanRuleException("loan.rule.gone");
		}
	}

	private Loan asBorrower(Long loanId, Long borrowerId) {
		return loans.findWithParties(loanId)
			.filter(l -> l.isBorrowedBy(borrowerId))
			.orElseThrow(() -> new LoanNotFoundException(loanId));
	}

	private Loan asOwner(Long loanId, Long ownerId) {
		return loans.findWithParties(loanId)
			.filter(l -> Objects.equals(l.getItem().getOwner().getId(), ownerId))
			.orElseThrow(() -> new LoanNotFoundException(loanId));
	}
}
