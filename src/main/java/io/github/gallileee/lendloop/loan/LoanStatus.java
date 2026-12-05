package io.github.gallileee.lendloop.loan;

public enum LoanStatus {
	// The borrower asked; the owner hasn't answered yet.
	REQUESTED,
	// The owner said yes; the borrower has the item until it's returned.
	ACTIVE,
	RETURNED,
	DECLINED,
	// The borrower withdrew the request before the owner answered.
	CANCELLED,
	// Nobody answered, but the borrower and the owner stopped sharing a group (one left or was
	// removed, or the group was deleted), so the borrower can't see the item any more.
	LAPSED;

	public boolean isOpen() {
		return this == REQUESTED || this == ACTIVE;
	}
}
