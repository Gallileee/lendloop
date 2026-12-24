package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemNotFoundException;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// Who may do what with a loan. The Loan entity checks which status changes are possible;
// this service checks that the right person asks for them:
//   borrower: request (needs a shared group, a lendable item that isn't theirs), cancel
//   owner:    approve with a due date, decline, mark returned, lend to someone outside the app
//   borrower: propose a later due date and take that back; owner: accept or decline it
// Anyone else gets LoanNotFoundException (404).
//
// Two writes that race (two requests at once, two approvals of the same item) are stopped by
// the unique constraints from V3__loans.sql. The repository flushes inside each method, so the
// violation surfaces here as a DataIntegrityViolationException and the controller reports it.
//
// Returning a loan and everything about a proposed due date lock the loan's row first. A save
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
	private final ReturnWatches watches;
	private final Dates dates;
	private final Clock clock;
	private final ApplicationEventPublisher events;

	public LoanService(LoanRepository loans, ItemRepository items, AppUserRepository users,
			GroupMemberRepository members, ReturnWatches watches, Dates dates, Clock clock, ApplicationEventPublisher events) {
		this.loans = loans;
		this.items = items;
		this.users = users;
		this.members = members;
		this.watches = watches;
		this.dates = dates;
		this.clock = clock;
		this.events = events;
	}

	// Everything the loans page shows, from the point of view of one user.
	public record Overview(List<Loan> incomingRequests, List<Loan> lentOut, List<Loan> borrowed,
			List<Loan> myRequests, List<Loan> history) {

		// Borrowers of my things who asked for more time.
		public List<Loan> extensionRequests() {
			return lentOut.stream().filter(Loan::isExtensionOpen).toList();
		}
	}

	// Everything that has a due date now, from the point of view of one user.
	public record Active(List<Loan> borrowed, List<Loan> lentOut) {
	}

	// One page of an item's loans; pages count from 1, also when there are no loans.
	public record ItemHistory(Item item, List<Loan> loans, long total, int page, int pages) {
	}

	// The dates a return-date input offers: today at the earliest, a suggestion, a year at most.
	public record DueDateRange(LocalDate min, LocalDate suggested, LocalDate max) {
	}

	// What a list of items looks like to one user: which are lent out (and to whom),
	// and which the user has already asked for.
	public record ItemLoanState(Map<Long, Loan> activeByItemId, Set<Long> requestedByMe) {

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
		if (loans.existsByItemIdAndStatus(itemId, LoanStatus.ACTIVE)) {
			throw new LoanRuleException("loan.rule.someoneHasIt");
		}
		if (loans.existsByItemIdAndBorrowerIdAndStatus(itemId, borrowerId, LoanStatus.REQUESTED)) {
			throw new LoanRuleException("loan.rule.alreadyAsked");
		}
		String note = note(message);
		Loan loan = loans.saveAndFlush(new Loan(item, users.getReferenceById(borrowerId), note, clock.instant()));
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.REQUESTED));
		return loan;
	}

	@Transactional
	public Loan approve(Long loanId, Long ownerId, LocalDate dueDate) {
		// If the borrower is deleting their account right now, this waits until that is done. The
		// other way round, the deletion waits for this and then finds a loan that isn't back yet.
		loans.findBorrowerId(loanId, ownerId).ifPresent(borrowerId -> {
			if (users.findAndLock(borrowerId).isEmpty()) {
				throw new LoanRuleException("loan.rule.gone");
			}
		});
		Loan loan = asOwner(loanId, ownerId);
		requireValidDueDate(dueDate);
		if (loans.existsByItemIdAndStatus(loan.getItem().getId(), LoanStatus.ACTIVE)) {
			throw new LoanRuleException("loan.rule.alreadyLent");
		}
		loan.approve(dueDate, clock.instant());
		loans.flush();
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.APPROVED));
		return loan;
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
		if (loans.existsByItemIdAndStatus(itemId, LoanStatus.ACTIVE)) {
			throw new LoanRuleException("loan.rule.alreadyLent");
		}
		// "grandma" after an earlier "Grandma" is the same person: keep the spelling already used.
		String known = loans.findOutsiderNamesOf(ownerId).stream()
			.filter(name::equalsIgnoreCase)
			.findFirst()
			.orElse(name);
		return loans.saveAndFlush(Loan.toOutsider(item, known, dueDate, clock.instant()));
	}

	@Transactional
	public Loan decline(Long loanId, Long ownerId) {
		Loan loan = asOwner(loanId, ownerId);
		loan.decline(clock.instant());
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.DECLINED));
		return loan;
	}

	// Also tells whoever is waiting for the item. A proposed due date still open is simply dropped.
	@Transactional
	public Loan markReturned(Long loanId, Long ownerId) {
		loans.findAndLock(loanId);
		Loan loan = asOwner(loanId, ownerId);
		loan.markReturned(clock.instant());
		loans.flush();
		watches.itemReturned(loan.getItem().getId());
		return loan;
	}

	// The borrower proposes a later due date; it only changes if the owner accepts.
	@Transactional
	public Loan askForExtension(Long loanId, Long borrowerId, LocalDate newDueDate, String message) {
		loans.findAndLock(loanId);
		Loan loan = asBorrower(loanId, borrowerId);
		String note = note(message);
		loan.askForExtension(newDueDate, note);
		DueDateRange allowed = extensionRange(loan);
		if (newDueDate == null || newDueDate.isBefore(allowed.min()) || newDueDate.isAfter(allowed.max())) {
			throw new LoanRuleException("loan.rule.extensionDate");
		}
		loans.flush();
		events.publishEvent(new RequestEvent(loan.getId(), RequestEvent.Kind.EXTENSION_ASKED));
		return loan;
	}

	// `shownDueDate` is the date the owner had in front of them: the borrower may have taken their
	// proposal back and made another one since.
	@Transactional
	public Loan acceptExtension(Long loanId, Long ownerId, LocalDate shownDueDate) {
		Loan loan = answeredExtension(loanId, ownerId, shownDueDate);
		// Nobody answered in time. Accepting now would only make the loan overdue from another day.
		if (loan.isExtensionOpen() && loan.getExtensionDueDate().isBefore(dates.today())) {
			throw new LoanRuleException("loan.rule.extensionPassed");
		}
		loan.acceptExtension();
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
		loans.findAndLock(loanId);
		Loan loan = asBorrower(loanId, borrowerId);
		loan.withdrawExtension();
		return loan;
	}

	private Loan answeredExtension(Long loanId, Long ownerId, LocalDate shownDueDate) {
		loans.findAndLock(loanId);
		Loan loan = asOwner(loanId, ownerId);
		if (loan.isExtensionOpen() && !loan.getExtensionDueDate().equals(shownDueDate)) {
			throw new LoanRuleException("loan.rule.extensionChanged");
		}
		return loan;
	}

	@Transactional
	public Loan cancel(Long loanId, Long borrowerId) {
		Loan loan = asBorrower(loanId, borrowerId);
		loan.cancel(clock.instant());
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
				loans.findForOwner(userId, EnumSet.of(LoanStatus.REQUESTED)),
				loans.findForOwner(userId, EnumSet.of(LoanStatus.ACTIVE)),
				loans.findForBorrower(userId, EnumSet.of(LoanStatus.ACTIVE)),
				loans.findForBorrower(userId, EnumSet.of(LoanStatus.REQUESTED)),
				loans.findRecentClosed(userId, CLOSED));
	}

	@Transactional(readOnly = true)
	public Active activeOf(Long userId) {
		return new Active(loans.findForBorrower(userId, EnumSet.of(LoanStatus.ACTIVE)),
				loans.findForOwner(userId, EnumSet.of(LoanStatus.ACTIVE)));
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
			return new ItemLoanState(Map.of(), Set.of());
		}
		Map<Long, Loan> active = loans.findActiveForItems(itemIds).stream()
			.collect(Collectors.toMap(l -> l.getItem().getId(), Function.identity()));
		Set<Long> requested = new HashSet<>(loans.findItemIdsRequestedBy(userId));
		requested.retainAll(itemIds);
		return new ItemLoanState(active, requested);
	}

	@Transactional(readOnly = true)
	public long openRequestsFor(Long ownerId) {
		return loans.countOpenRequestsFor(ownerId);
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

	// The dates a borrower can propose for each of these loans, by loan id; a loan already due a year
	// from now has none.
	public Map<Long, DueDateRange> extensionRanges(Collection<Loan> borrowed) {
		return borrowed.stream()
			.filter(l -> !extensionRange(l).min().isAfter(extensionRange(l).max()))
			.collect(Collectors.toMap(Loan::getId, this::extensionRange));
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

	private void requireValidDueDate(LocalDate dueDate) {
		LocalDate today = dates.today();
		if (dueDate == null || dueDate.isBefore(today) || dueDate.isAfter(today.plusDays(MAX_LOAN_DAYS))) {
			throw new LoanRuleException("loan.rule.dueDate");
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
