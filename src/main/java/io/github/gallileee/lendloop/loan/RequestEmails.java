package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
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
import org.springframework.scheduling.annotation.Async;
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
// A borrower's proposal for a later due date and the owner's answer to it go the same way.
//
// Runs after the request's transaction has committed (TransactionalEventListener's default
// phase), so a request that is rolled back (e.g. it lost a race to a unique constraint) never
// sends an email, and a mail server that is down never undoes the request: the failure is only
// logged, and the change is still on the Loans page. Not retried, like the owner's overdue notice.
//
// It runs in the same request thread, so the page waits for the mail server. The exception is
// sendDeleted, for the requests that went with a deleted account.
@Component
class RequestEmails {

	private static final Logger log = LoggerFactory.getLogger(RequestEmails.class);

	private final LoanRepository loans;
	private final ReminderMailer mailer;
	private final Clock clock;
	private final AppUserRepository users;

	RequestEmails(LoanRepository loans, ReminderMailer mailer, Clock clock, AppUserRepository users) {
		this.loans = loans;
		this.mailer = mailer;
		this.clock = clock;
		this.users = users;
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
			// No user id and no address next to the loan's id: the line may outlive the borrower's account.
			log.warn("Could not email the {} about loan {} ({}): {}", kind.toOwner() ? "owner" : "borrower",
					loan.getId(), kind, Mailer.reason(e));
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
		sendOnePerPerson(event.lapses().stream()
			.map(lapse -> new Lapse(loans.findWithParties(lapse.loanId()).orElse(null), lapse.kind()))
			.toList());
	}

	// The requests that went with a deleted account, by the same rules. The event brings them along,
	// since there is nothing left to load, so this needs no transaction. In the background: the
	// person is leaving and must be logged out whether or not the mail server answers.
	@Async("applicationTaskExecutor")
	@TransactionalEventListener
	void sendDeleted(DeletedAccountRequests.Deleted event) {
		sendOnePerPerson(event.requests());
	}

	private void sendOnePerPerson(List<Lapse> closed) {
		// In the order the requests were closed, so the emails and their lines are predictable.
		Map<Long, List<Lapse>> byRecipient = new LinkedHashMap<>();
		Map<Long, AppUser> recipients = new HashMap<>();
		for (Lapse lapse : closed) {
			AppUser to = recipient(lapse.loan(), lapse.kind());
			if (to != null) {
				recipients.putIfAbsent(to.getId(), to);
				byRecipient.computeIfAbsent(to.getId(), id -> new ArrayList<>()).add(lapse);
			}
		}
		byRecipient.forEach((id, lapses) -> {
			try {
				// The emails before this one may have taken a while: someone who has deleted their
				// account since gets nothing more.
				if (!users.existsById(id)) {
					return;
				}
				if (lapses.size() == 1) {
					mailer.sendRequestEmail(lapses.get(0).loan(), lapses.get(0).kind());
				}
				else {
					mailer.sendLapseDigest(recipients.get(id), lapses);
				}
			}
			catch (MailException e) {
				log.warn("Could not email user {} about {} closed requests: {}", id, lapses.size(), Mailer.reason(e));
			}
			// Anything else too: the next person's email doesn't depend on this one.
			catch (RuntimeException e) {
				log.warn("Could not email user {} about {} closed requests", id, lapses.size(), e);
			}
		});
	}

	// One closed request (its loan is null if it is gone), and whether its recipient is the owner or the borrower.
	record Lapse(Loan loan, RequestEvent.Kind kind) {
	}

	// Who should get the email for this change, or null if nobody: the loan is gone or has
	// changed again (the email would be out of date), it's a follow-up to a request email the
	// owner never got, or the recipient turned these emails off or hasn't confirmed their address.
	private static AppUser recipient(Loan loan, RequestEvent.Kind kind) {
		if (loan == null || !kind.isCurrent(loan)) {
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
