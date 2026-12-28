package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.group.MembershipEndListener;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// A borrow request only makes sense while the borrower can see the item, that is while the
// borrower and the owner share a group (the same rule LoanService.request checks). When someone
// leaves, is removed or their group is deleted, their open requests to people they no longer share
// a group with, and those people's requests for their things, become LAPSED. Without this the
// owner could still approve a request from someone who isn't in any of their groups, and the
// borrower would wait for an item they can no longer find.
//
// Reservations end the same way: nothing has changed hands yet.
//
// Agreed loans (ACTIVE) stay: the thing still has to come back. Requests between people who are
// still together in another group stay open too. Each of the two who didn't cause it (the actor:
// the leaver, or the group owner who removed someone or deleted the group) is told by email once
// the transaction commits (RequestEmails); the owner only if they were emailed about the request.
// Each person gets one email per action, listing all their closed requests.
//
// "Tell me when it's back" between them ends the same way (ReturnWatches), without an email.
@Component
class LapsedRequests implements MembershipEndListener {

	private final LoanRepository loans;
	private final GroupMemberRepository members;
	private final ReturnWatches watches;
	private final Clock clock;

	private final ApplicationEventPublisher events;

	LapsedRequests(LoanRepository loans, GroupMemberRepository members, ReturnWatches watches, Clock clock,
			ApplicationEventPublisher events) {
		this.loans = loans;
		this.members = members;
		this.watches = watches;
		this.clock = clock;
		this.events = events;
	}

	// MANDATORY: only meaningful inside the transaction that deleted the memberships.
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public int membershipsEnded(Collection<Long> userIds, Long actorId) {
		if (userIds.isEmpty()) {
			return 0;
		}
		watches.membershipsEnded(userIds);
		Instant now = clock.instant();
		// Several requests between the same two people need one check, not one each.
		Map<List<Long>, Boolean> together = new HashMap<>();
		int closed = 0;
		List<RequestEvent> lapses = new ArrayList<>();
		Set<Long> freed = new LinkedHashSet<>();
		for (Long loanId : loans.findOpenRequestIdsInvolving(userIds)) {
			// Locked before it is read: its owner may be handing the thing over at this moment, and a
			// thing that has changed hands still has to come back.
			Loan loan = loans.findAndLock(loanId).orElse(null);
			if (loan == null || !loan.getStatus().isOpen() || loan.getStatus() == LoanStatus.ACTIVE) {
				continue;
			}
			Long borrowerId = loan.getBorrower().getId();
			Long ownerId = loan.getItem().getOwner().getId();
			boolean shared = together.computeIfAbsent(List.of(borrowerId, ownerId),
					pair -> members.shareAGroup(borrowerId, ownerId));
			if (!shared) {
				if (loan.getStatus() == LoanStatus.RESERVED) {
					freed.add(loan.getItem().getId());
				}
				loan.lapse(now);
				closed++;
				if (!ownerId.equals(actorId)) {
					lapses.add(new RequestEvent(loan.getId(), RequestEvent.Kind.LAPSED_TO_OWNER));
				}
				if (!borrowerId.equals(actorId)) {
					lapses.add(new RequestEvent(loan.getId(), RequestEvent.Kind.LAPSED_TO_BORROWER));
				}
			}
		}
		loans.flush();
		freed.forEach(watches::itemReturned);
		// One event for the whole action, so each person gets one email for all their requests.
		if (!lapses.isEmpty()) {
			events.publishEvent(new RequestsLapsed(lapses));
		}
		return closed;
	}
}
