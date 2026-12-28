package io.github.gallileee.lendloop.loan;

// Published by LoanService when a borrow request is made, answered or withdrawn, and by
// LapsedRequests when it closes because its two people no longer share a group; RequestEmails
// tells the other side once the change is committed. Only the id travels: the listener loads the
// loan itself, after the publishing transaction has ended.
record RequestEvent(Long loanId, Kind kind) {

	enum Kind {
		// A group member asked for an item: the owner is told.
		REQUESTED(LoanStatus.REQUESTED),
		// The owner lent it: the borrower is told until when.
		APPROVED(LoanStatus.ACTIVE),
		// The owner agreed to lend it for the days that were asked for: the borrower is told.
		RESERVED(LoanStatus.RESERVED),
		// The owner can't lend it on those days after all: the borrower is told.
		CALLED_OFF(LoanStatus.CANCELLED),
		// The owner said no: the borrower is told.
		DECLINED(LoanStatus.DECLINED),
		// The borrower took the request or the reservation back: the owner is told, but only if they
		// know about it (Loan.isKnownToOwner).
		WITHDRAWN(LoanStatus.CANCELLED),
		// The two people stopped sharing a group, so the request closed (LapsedRequests). Each of
		// them who didn't cause it is told: the owner only if they were emailed about the request.
		LAPSED_TO_OWNER(LoanStatus.LAPSED),
		LAPSED_TO_BORROWER(LoanStatus.LAPSED),
		// The other person deleted their account, and the open request went with it
		// (DeletedAccountRequests). The owner is told only if they were emailed about the request.
		DELETED_TO_OWNER(LoanStatus.REQUESTED),
		DELETED_TO_BORROWER(LoanStatus.REQUESTED),
		// The borrower asked for more time: the owner is told. Right away, also with one email a day,
		// because the due date may come before the evening.
		EXTENSION_ASKED(LoanStatus.ACTIVE),
		// The owner's answer to that: the borrower is told.
		EXTENSION_ACCEPTED(LoanStatus.ACTIVE),
		EXTENSION_DECLINED(LoanStatus.ACTIVE);

		// The status the loan has right after this change. If it has moved on by the time the
		// email is written, the email would be out of date and isn't sent.
		final LoanStatus status;

		Kind(LoanStatus status) {
			this.status = status;
		}

		// Who gets the email: the owner hears of new requests and what happens to them later, the
		// borrower hears the owner's answers, lapses the owner caused and that the owner is gone.
		boolean toOwner() {
			return this == REQUESTED || this == WITHDRAWN || this == LAPSED_TO_OWNER
					|| this == DELETED_TO_OWNER || this == EXTENSION_ASKED;
		}

		// Whether the loan still is what the email would say.
		boolean isCurrent(Loan loan) {
			return (loan.getStatus() == status || (goesWithAccount() && loan.getStatus() == LoanStatus.RESERVED))
					&& switch (this) {
				case EXTENSION_ASKED -> loan.isExtensionOpen();
				case EXTENSION_DECLINED -> loan.isExtensionDeclined();
				default -> true;
			};
		}

		private boolean goesWithAccount() {
			return this == DELETED_TO_OWNER || this == DELETED_TO_BORROWER;
		}

		// A later email to the owner about a request. Only sent if they know about it: news about a
		// request they never heard of would only confuse.
		boolean followsUpOwnerEmail() {
			return this == WITHDRAWN || this == LAPSED_TO_OWNER || this == DELETED_TO_OWNER;
		}
	}
}
