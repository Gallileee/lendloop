package io.github.gallileee.lendloop.loan;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// The open requests to and from an account that is about to be deleted. They go with it (on delete
// cascade), so without a word the owner could keep a thing aside for nobody, and the borrower would
// wait for an answer that can't come. RequestEmails tells the other person once the deletion is
// committed. Nothing about it is stored: the person who left asked to be erased.
@Component
public class DeletedAccountRequests {

	private final LoanRepository loans;
	private final ApplicationEventPublisher events;

	DeletedAccountRequests(LoanRepository loans, ApplicationEventPublisher events) {
		this.loans = loans;
		this.events = events;
	}

	// Published once per deletion. It carries the loaded requests, with their item and both people,
	// because by the time it is handled the rows no longer exist.
	record Deleted(List<RequestEmails.Lapse> requests) {

		Deleted {
			requests = List.copyOf(requests);
		}
	}

	// MANDATORY: must be called in the transaction that deletes the account, before it does.
	@Transactional(propagation = Propagation.MANDATORY)
	public void accountIsBeingDeleted(Long userId) {
		List<RequestEmails.Lapse> requests = new ArrayList<>();
		for (Loan loan : loans.findOpenRequestsInvolving(Set.of(userId))) {
			requests.add(new RequestEmails.Lapse(loan, loan.isBorrowedBy(userId)
					? RequestEvent.Kind.DELETED_TO_OWNER : RequestEvent.Kind.DELETED_TO_BORROWER));
		}
		if (!requests.isEmpty()) {
			events.publishEvent(new Deleted(requests));
		}
	}
}
