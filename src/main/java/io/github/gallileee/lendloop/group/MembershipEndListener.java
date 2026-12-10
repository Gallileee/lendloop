package io.github.gallileee.lendloop.group;

import java.util.Collection;

// What else changes when people stop being in a group. GroupService calls it in the same
// transaction, right after the memberships are gone (leave, remove, delete), so the two can't get
// out of step. The loan package implements it (LapsedRequests): groups don't need to know loans.
public interface MembershipEndListener {

	// userIds lost a membership just now, because actorId left, removed them or deleted the group.
	// Returns how many open borrow requests were closed because their borrower and the item's owner
	// no longer share any group.
	int membershipsEnded(Collection<Long> userIds, Long actorId);
}
