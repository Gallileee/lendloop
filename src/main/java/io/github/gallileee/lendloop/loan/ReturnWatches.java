package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.Dates;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// "Tell me when it's back" on a lent-out item. An entry ends when the item is returned (everyone
// waiting gets one email, ReturnWatchEmails), when its two people no longer share a group
// (LapsedRequests), and when the item stops being lendable (ItemService.update). Deleting the item
// or an account takes it along (on delete cascade).
//
// Nobody is shown who is waiting, not even the owner.
@Service
public class ReturnWatches {

	private final ReturnWatchRepository watches;
	private final LoanRepository loans;
	private final ItemRepository items;
	private final AppUserRepository users;
	private final GroupMemberRepository members;
	private final Clock clock;
	private final Dates dates;
	private final ApplicationEventPublisher events;

	ReturnWatches(ReturnWatchRepository watches, LoanRepository loans, ItemRepository items, AppUserRepository users,
			GroupMemberRepository members, Clock clock, Dates dates, ApplicationEventPublisher events) {
		this.watches = watches;
		this.loans = loans;
		this.items = items;
		this.users = users;
		this.members = members;
		this.clock = clock;
		this.dates = dates;
		this.events = events;
	}

	// Published once per return, with the people to tell in the order they asked.
	record ItemBack(Long itemId, List<Long> userIds) {

		ItemBack {
			userIds = List.copyOf(userIds);
		}
	}

	// Asking twice keeps the one entry. The loan is locked first, so an entry can't slip in behind a
	// return that is just being recorded and wait for nothing; then the item, for the same reason
	// against its owner taking it off the shelf.
	@Transactional
	public Item watch(Long itemId, Long userId) {
		boolean lentOut = loans.findActiveAndLock(itemId).filter(l -> l.getStatus() == LoanStatus.ACTIVE).isPresent();
		Item item = items.findAndLock(itemId)
			.filter(Item::isAvailable)
			.filter(i -> i.getOwner().getId().equals(userId) || members.shareAGroup(userId, i.getOwner().getId()))
			// The same answer whatever the reason: don't reveal things the user can't see.
			.orElseThrow(() -> new LoanRuleException("loan.rule.noSuchItem"));
		if (item.getOwner().getId().equals(userId)) {
			throw new LoanRuleException("loan.rule.ownItem");
		}
		if (!lentOut) {
			throw new LoanRuleException("watch.rule.atHome");
		}
		if (loans.existsByItemIdAndBorrowerIdAndStatus(itemId, userId, LoanStatus.ACTIVE)) {
			throw new LoanRuleException("watch.rule.youHaveIt");
		}
		AppUser user = users.findById(userId).orElseThrow(() -> new LoanRuleException("loan.rule.noSuchItem"));
		// The email is the only way they'd hear, so say it now instead of never writing.
		if (!user.isEmailVerified()) {
			throw new LoanRuleException("watch.rule.unconfirmed");
		}
		if (!user.mayBeEmailed(EmailList.REQUESTS)) {
			throw new LoanRuleException("watch.rule.emailsOff");
		}
		if (!watches.existsByItemIdAndUserId(itemId, userId)) {
			watches.saveAndFlush(new ReturnWatch(item, user, clock.instant()));
		}
		return item;
	}

	@Transactional
	public void stop(Long itemId, Long userId) {
		watches.deleteByItemIdAndUserId(itemId, userId);
	}

	// Whether the email would be sent. Someone already waiting may have turned these emails off since.
	@Transactional(readOnly = true)
	public boolean canTell(Long userId) {
		return users.findById(userId).filter(u -> u.mayBeEmailed(EmailList.REQUESTS)).isPresent();
	}

	@Transactional(readOnly = true)
	public Set<Long> itemsWatchedBy(Long userId) {
		return Set.copyOf(watches.findItemIdsWatchedBy(userId));
	}

	// The item came back, or a reservation of it ended. While someone else has it, or has it reserved from
	// today, everyone goes on waiting.
	//
	// MANDATORY: in the transaction that changed the loan and holds its lock, so the entries
	// are gone exactly when the emails are sent, and two clicks can't send them twice.
	@Transactional(propagation = Propagation.MANDATORY)
	void itemReturned(Long itemId) {
		LocalDate today = dates.today();
		if (loans.findTaking(List.of(itemId)).stream().anyMatch(l -> l.takes(today, today, today))) {
			return;
		}
		List<Long> waiting = watches.findUserIdsWaitingFor(itemId);
		if (!waiting.isEmpty()) {
			watches.deleteByItemId(itemId);
			events.publishEvent(new ItemBack(itemId, waiting));
		}
	}

	// MANDATORY: in the transaction that ended the memberships, after they are gone.
	@Transactional(propagation = Propagation.MANDATORY)
	void membershipsEnded(Collection<Long> userIds) {
		watches.deleteAll(watches.findInvolving(userIds).stream()
			.filter(w -> !members.shareAGroup(w.getUser().getId(), w.getItem().getOwner().getId()))
			.toList());
	}
}
