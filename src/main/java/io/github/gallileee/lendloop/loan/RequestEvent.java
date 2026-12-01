package io.github.gallileee.lendloop.loan;

// Published by LoanService when a borrow request is made, answered or withdrawn; RequestEmails
// tells the other side once the change is committed. Only the id travels: the listener loads the
// loan itself, after the publishing transaction has ended.
record RequestEvent(Long loanId, Kind kind) {

	enum Kind {
		// A group member asked for an item: the owner is told.
		REQUESTED(LoanStatus.REQUESTED),
		// The owner lent it: the borrower is told until when.
		APPROVED(LoanStatus.ACTIVE),
		// The owner said no: the borrower is told.
		DECLINED(LoanStatus.DECLINED),
		// The borrower took the request back: the owner is told, but only if they were emailed
		// about the request in the first place.
		WITHDRAWN(LoanStatus.CANCELLED);

		// The status the loan has right after this change. If it has moved on by the time the
		// email is written, the email would be out of date and isn't sent.
		final LoanStatus status;

		Kind(LoanStatus status) {
			this.status = status;
		}

		// Who gets the email: the borrower hears the owner's answers, the owner everything else.
		boolean toOwner() {
			return this == REQUESTED || this == WITHDRAWN;
		}
	}
}
