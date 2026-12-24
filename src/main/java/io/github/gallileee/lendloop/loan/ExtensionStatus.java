package io.github.gallileee.lendloop.loan;

// A borrower's proposal for a later due date. There is no ACCEPTED: accepting moves the due date
// and clears the proposal.
public enum ExtensionStatus {
	OPEN, DECLINED
}
