package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.Dates;
import java.time.LocalDate;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Once a day, emails borrowers whose loan is due tomorrow or overdue (rules in
// Loan.reminderDueOn), and owners on the first day their item is overdue (Loan.ownerNoticeDueOn).
// Someone outside the app has no email address here, so for those loans the owner gets the
// borrower's reminders instead (due tomorrow, then overdue weekly), to pass on in person.
// Each user chooses which of these they get on the Settings page, and nobody is emailed before
// confirming their address (AppUser.mayBeEmailed).
//
// A reservation reminds both sides once, the day before it begins (Loan.pickupReminderDueOn), and closes
// by itself when its last day has passed.
//
// Each handled loan is recorded right away, so a crash halfway through or a second run the
// same day doesn't send it twice. A failed borrower email is not recorded and is tried again
// on the next run; the other loans still get theirs. A failed owner email is only logged:
// retrying it would send the borrower's reminder twice.
//
// Assumes one running instance of the app: two instances would both send.
@Component
class LoanReminderJob {

	private static final Logger log = LoggerFactory.getLogger(LoanReminderJob.class);

	private final LoanRepository loans;
	private final ReminderMailer mailer;
	private final Dates dates;
	private final LoanService loanService;

	LoanReminderJob(LoanRepository loans, LoanService loanService, ReminderMailer mailer, Dates dates) {
		this.loans = loans;
		this.loanService = loanService;
		this.mailer = mailer;
		this.dates = dates;
	}

	// "-" turns it off (the tests do, and call sendReminders themselves).
	@Scheduled(cron = "${lendloop.reminders.cron}")
	void runDaily() {
		sendReminders(dates.today());
	}

	// Just after midnight, and when the app starts, in case it was off then.
	@Scheduled(cron = "${lendloop.past-days.cron}")
	@EventListener(ApplicationReadyEvent.class)
	void closePastDays() {
		try {
			int closed = loanService.expirePast();
			if (closed > 0) {
				log.info("Closed {} request(s) and reservation(s) whose days have passed", closed);
			}
		}
		catch (RuntimeException e) {
			log.warn("Could not close the requests and reservations whose days have passed; trying again next time", e);
		}
	}

	private int sendPickupReminders(LocalDate today) {
		int sent = 0;
		for (Loan listed : loans.findReservedFrom(today.plusDays(1))) {
			sent += remindOf(listed.getId(), today, true) + remindOf(listed.getId(), today, false);
			loans.recordPickupReminder(listed.getId(), today);
		}
		return sent;
	}

	// One side of a reservation. It is read again, because an email before this one may have taken a while
	// and it may be called off by now. A failed email is only logged: the other side's was sent.
	private int remindOf(Long loanId, LocalDate today, boolean borrower) {
		Loan loan = loans.findWithParties(loanId).filter(l -> l.pickupReminderDueOn(today)).orElse(null);
		if (loan == null || !(borrower ? loan.getBorrower().mayBeEmailed(EmailList.BORROWED)
				: loan.getItem().getOwner().mayBeEmailed(EmailList.LENT))) {
			return 0;
		}
		Loan lentNow = loans.findTaking(List.of(loan.getItem().getId())).stream()
			.filter(l -> l.getStatus() == LoanStatus.ACTIVE)
			.findFirst()
			.orElse(null);
		try {
			if (borrower) {
				mailer.sendPickupReminder(loan, lentNow);
			}
			else {
				mailer.sendHandOverReminder(loan, lentNow);
			}
			return 1;
		}
		catch (MailException ex) {
			log.warn("Could not send the reminder of reservation {}: {}", loanId, Mailer.reason(ex));
			return 0;
		}
	}

	// Returns how many emails were sent.
	int sendReminders(LocalDate today) {
		int sent = sendPickupReminders(today);
		for (Loan listed : loans.findActiveDueBy(today.plusDays(1))) {
			Loan loan = stillDue(listed, today);
			if (loan == null) {
				continue;
			}
			ReminderKind kind = loan.reminderDueOn(today).orElseThrow();
			if (loan.isOutsideApp()) {
				// The owner is the only one emailed, so a failure can simply be retried next run.
				if (loan.getItem().getOwner().mayBeEmailed(EmailList.LENT)) {
					try {
						mailer.sendOwnerReminder(loan, kind, today);
						sent++;
					}
					catch (MailException ex) {
						log.warn("Could not send the owner the {} reminder for loan {}: {}", kind, loan.getId(),
								Mailer.reason(ex));
						continue;
					}
				}
				loans.recordReminder(loan.getId(), today);
				continue;
			}
			if (loan.getBorrower().mayBeEmailed(EmailList.BORROWED)) {
				try {
					mailer.send(loan, kind, today);
					sent++;
				}
				catch (MailException ex) {
					log.warn("Could not send the {} reminder for loan {}: {}", kind, loan.getId(), Mailer.reason(ex));
					continue;
				}
			}
			// The borrower's email may have taken a while too.
			loan = stillDue(loan, today);
			if (loan == null) {
				continue;
			}
			// The owner of an in-app loan hears once, with the borrower's first overdue reminder.
			if (loan.ownerNoticeDueOn(today) && loan.getItem().getOwner().mayBeEmailed(EmailList.LENT)) {
				try {
					mailer.sendOwnerNotice(loan, today);
					sent++;
				}
				catch (MailException ex) {
					log.warn("Could not tell the owner that loan {} is overdue: {}", loan.getId(), Mailer.reason(ex));
				}
			}
			// Recorded even if nobody wanted an email, so the owner notice stays a one-off.
			loans.recordReminder(loan.getId(), today);
		}
		log.info("Sent {} loan email(s) for {}", sent, today);
		return sent;
	}

	// The loan as it is now, or null if it needs no reminder any more. A slow mail server can hold
	// up a run for minutes; meanwhile the item may have come back and the borrower even deleted
	// their account, and neither side should be emailed about it then.
	private Loan stillDue(Loan listed, LocalDate today) {
		if (listed.reminderDueOn(today).isEmpty()) {
			return null;
		}
		return loans.findWithParties(listed.getId())
			.filter(loan -> loan.reminderDueOn(today).isPresent())
			.orElse(null);
	}
}
