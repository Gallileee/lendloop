package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Once a day, emails each owner who chose it (Settings, AppUser.requestDigest) the borrow requests
// for their things that are still open and that they weren't emailed about yet. RequestEmails
// sends these owners nothing when a request is made. One open request gets the usual request
// email; more get one list.
//
// A request withdrawn or answered before the run is no longer open, so it isn't listed, and since
// the owner never heard of it, its withdrawal sent nothing either. Each listed request is recorded
// as emailed (Loan.ownerEmailedAt), so the next run doesn't repeat it and a later withdrawal or
// lapse tells the owner as usual.
//
// A failed email is only logged and not recorded, so the next run tries again; the other owners
// still get theirs. Owners who turned request emails off, or haven't confirmed their address, get
// nothing and nothing is recorded: if they turn them on again, the next run lists what is still
// open. Assumes one running instance of the app, like LoanReminderJob.
@Component
class RequestDigestJob {

	private static final Logger log = LoggerFactory.getLogger(RequestDigestJob.class);

	private final LoanRepository loans;
	private final ReminderMailer mailer;
	private final Clock clock;

	RequestDigestJob(LoanRepository loans, ReminderMailer mailer, Clock clock) {
		this.loans = loans;
		this.mailer = mailer;
		this.clock = clock;
	}

	// "-" turns it off (the tests do, and call sendDigests themselves).
	@Scheduled(cron = "${lendloop.request-digest.cron}")
	void runDaily() {
		sendDigests();
	}

	// Returns how many emails were sent.
	int sendDigests() {
		int sent = 0;
		for (Long ownerId : loans.findOwnersForDigest()) {
			// Read when this owner's turn comes: the emails before may have taken a while, and a
			// request can be withdrawn, or gone with a deleted account, by now.
			List<Loan> requests = loans.findRequestsForDigest(ownerId);
			if (requests.isEmpty() || !requests.get(0).getItem().getOwner().mayBeEmailed(EmailList.REQUESTS)) {
				continue;
			}
			AppUser owner = requests.get(0).getItem().getOwner();
			try {
				if (requests.size() == 1) {
					mailer.sendRequestEmail(requests.get(0), RequestEvent.Kind.REQUESTED);
				}
				else {
					mailer.sendRequestDigest(owner, requests);
				}
			}
			catch (MailException e) {
				log.warn("Could not email user {} the {} new request(s); trying again next run: {}", owner.getId(),
						requests.size(), Mailer.reason(e));
				continue;
			}
			sent++;
			Instant now = clock.instant();
			requests.forEach(loan -> loans.recordOwnerEmailed(loan.getId(), now));
		}
		log.info("Sent {} daily request email(s)", sent);
		return sent;
	}
}
