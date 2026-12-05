package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.group.GroupMemberRepository;
import io.github.gallileee.lendloop.group.MembershipEndListener;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
// Agreed loans (ACTIVE) stay: the thing still has to come back. Requests between people who are
// still together in another group stay open too. Nobody is emailed (see PROGRESS.md).
@Component
class LapsedRequests implements MembershipEndListener {

	private final LoanRepository loans;
	private final GroupMemberRepository members;
	private final Clock clock;

	LapsedRequests(LoanRepository loans, GroupMemberRepository members, Clock clock) {
		this.loans = loans;
		this.members = members;
		this.clock = clock;
	}

	// MANDATORY: only meaningful inside the transaction that deleted the memberships.
	@Override
	@Transactional(propagation = Propagation.MANDATORY)
	public int membershipsEnded(Collection<Long> userIds) {
		if (userIds.isEmpty()) {
			return 0;
		}
		List<Loan> open = loans.findOpenRequestsInvolving(userIds);
		Instant now = clock.instant();
		// Several requests between the same two people need one check, not one each.
		Map<List<Long>, Boolean> together = new HashMap<>();
		int closed = 0;
		for (Loan loan : open) {
			Long borrowerId = loan.getBorrower().getId();
			Long ownerId = loan.getItem().getOwner().getId();
			boolean shared = together.computeIfAbsent(List.of(borrowerId, ownerId),
					pair -> members.shareAGroup(borrowerId, ownerId));
			if (!shared) {
				loan.lapse(now);
				closed++;
			}
		}
		loans.flush();
		return closed;
	}
}
