package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;

// Emails the other side of a borrow request: the owner when someone asks, the borrower when the
// owner answers, and the owner again when the borrower withdraws a request the owner was emailed
// about (otherwise the owner may set the thing aside for nobody). When a request lapses because
// the two stopped sharing a group, whoever didn't cause it is told (LapsedRequests). A follow-up
// the owner never heard the request for sends nothing: it would only confuse.
//
// Runs after the request's transaction has committed (TransactionalEventListener's default
// phase), so a request that is rolled back (e.g. it lost a race to a unique constraint) never
// sends an email, and a mail server that is down never undoes the request: the failure is only
// logged, and the change is still on the Loans page. Not retried, like the owner's overdue notice.
//
// It runs in the same request thread, so the page waits for the mail server.
@Component
class RequestEmails {

	private static final Logger log = LoggerFactory.getLogger(RequestEmails.class);

	private final LoanRepository loans;
	private final ReminderMailer mailer;
	private final Clock clock;

	RequestEmails(LoanRepository loans, ReminderMailer mailer, Clock clock) {
		this.loans = loans;
		this.mailer = mailer;
		this.clock = clock;
	}

	// A new transaction, because the publishing one is over by now.
	@TransactionalEventListener
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	void send(RequestEvent event) {
		RequestEvent.Kind kind = event.kind();
		Loan loan = loans.findWithParties(event.loanId()).orElse(null);
		if (loan == null || loan.getStatus() != kind.status) {
			// Deleted or changed again in the meantime: the email would be out of date.
			return;
		}
		if (kind.followsUpOwnerEmail() && !loan.wasOwnerEmailed()) {
			return;
		}
		AppUser to = kind.toOwner() ? loan.getItem().getOwner() : loan.getBorrower();
		if (to == null || !to.mayBeEmailed(EmailList.REQUESTS)) {
			return;
		}
		try {
			mailer.sendRequestEmail(loan, kind);
		}
		catch (MailException e) {
			log.warn("Could not email user {} about loan {} ({})", to.getId(), loan.getId(), kind, e);
			return;
		}
		if (kind == RequestEvent.Kind.REQUESTED) {
			loans.recordOwnerEmailed(loan.getId(), clock.instant());
		}
	}
}
