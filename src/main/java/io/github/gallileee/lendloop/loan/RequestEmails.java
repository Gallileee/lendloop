package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
// the two stopped sharing a group, whoever didn't cause it is told (LapsedRequests), in one email
// per person for all the requests that one leave, removal or deletion closed. A follow-up
// the owner never heard the request for sends nothing: it would only confuse. An owner who chose
// one email a day hears of new requests from RequestDigestJob instead.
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
		AppUser to = recipient(loan, kind);
		if (to == null) {
			return;
		}
		// The owner chose one email a day: RequestDigestJob tells them in the evening.
		if (kind == RequestEvent.Kind.REQUESTED && to.isRequestDigest()) {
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

	// The requests one leave, removal or group deletion closed: each request is checked as above,
	// then each person gets one email for everything left. With one request that is the usual
	// lapse email; with more, a list. A mail failure for one person doesn't stop the next.
	@TransactionalEventListener
	@Transactional(propagation = Propagation.REQUIRES_NEW)
	void sendLapses(RequestsLapsed event) {
		// In the order the requests were closed, so the emails and their lines are predictable.
		Map<Long, List<Lapse>> byRecipient = new LinkedHashMap<>();
		Map<Long, AppUser> recipients = new HashMap<>();
		for (RequestEvent lapse : event.lapses()) {
			Loan loan = loans.findWithParties(lapse.loanId()).orElse(null);
			AppUser to = recipient(loan, lapse.kind());
			if (to != null) {
				recipients.putIfAbsent(to.getId(), to);
				byRecipient.computeIfAbsent(to.getId(), id -> new ArrayList<>()).add(new Lapse(loan, lapse.kind()));
			}
		}
		byRecipient.forEach((id, lapses) -> {
			try {
				if (lapses.size() == 1) {
					mailer.sendRequestEmail(lapses.get(0).loan(), lapses.get(0).kind());
				}
				else {
					mailer.sendLapseDigest(recipients.get(id), lapses);
				}
			}
			catch (MailException e) {
				log.warn("Could not email user {} about {} closed requests", id, lapses.size(), e);
			}
		});
	}

	// One closed request in a digest, and whether its recipient is the owner or the borrower.
	record Lapse(Loan loan, RequestEvent.Kind kind) {
	}

	// Who should get the email for this change, or null if nobody: the loan is gone or has
	// changed again (the email would be out of date), it's a follow-up to a request email the
	// owner never got, or the recipient turned these emails off or hasn't confirmed their address.
	private static AppUser recipient(Loan loan, RequestEvent.Kind kind) {
		if (loan == null || loan.getStatus() != kind.status) {
			return null;
		}
		if (kind.followsUpOwnerEmail() && !loan.wasOwnerEmailed()) {
			return null;
		}
		AppUser to = kind.toOwner() ? loan.getItem().getOwner() : loan.getBorrower();
		if (to == null || !to.mayBeEmailed(EmailList.REQUESTS)) {
			return null;
		}
		return to;
	}
}
