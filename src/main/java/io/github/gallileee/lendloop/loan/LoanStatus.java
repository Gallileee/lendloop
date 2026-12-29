package io.github.gallileee.lendloop.loan;

public enum LoanStatus {
	// The borrower asked; the owner hasn't answered yet.
	REQUESTED,
	// The owner agreed to lend it for certain days, and it hasn't changed hands yet.
	RESERVED,
	// The owner said yes; the borrower has the item until it's returned.
	ACTIVE,
	RETURNED,
	DECLINED,
	// The borrower withdrew the request before the owner answered, or either of them called the
	// reservation off.
	CANCELLED,
	// Nobody answered, but the borrower and the owner stopped sharing a group (one left or was
	// removed, or the group was deleted), so the borrower can't see the item any more.
	LAPSED,
	// The days it was asked or reserved for have passed.
	EXPIRED,
	// The owner gave it, or those days, to someone else. The borrower waits in line instead (WaitingList).
	TAKEN;

	public boolean isOpen() {
		return this == REQUESTED || this == RESERVED || this == ACTIVE;
	}
}
