package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.user.EmailList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.mail.MailException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// Moves the waiting lists on and tells the people in them: whose turn it is, whose request or turn ended
// because someone else got the thing, and that a thing is gone. All in the background, after the change has
// committed: the owner's page shouldn't wait for other people's emails.
//
// A turn ends by the clock, and a server that sleeps or restarts misses that. So the lists are also looked
// through regularly and at every start. The next person's day begins when it is given, so nobody loses
// time to a sleeping server; until then others can't ask before them (WaitingList.isJumpingTheLine).
//
// Each turn is announced once: whoever sends the email claims it first. If the mail server refuses it, the
// turn goes to the next in line, and the one who couldn't be told is tried again in a later run. The other
// emails here are sent once and not retried; the Loans page says the same.
@Component
class WaitingTurns {

	private static final Logger log = LoggerFactory.getLogger(WaitingTurns.class);

	private final WaitingList list;
	private final LoanRepository loans;
	private final AppUserRepository users;
	private final ReminderMailer mailer;

	WaitingTurns(WaitingList list, LoanRepository loans, AppUserRepository users, ReminderMailer mailer) {
		this.list = list;
		this.loans = loans;
		this.users = users;
		this.mailer = mailer;
	}

	@Async("applicationTaskExecutor")
	@TransactionalEventListener
	void review(WaitingList.Review event) {
		event.itemIds().forEach(this::moveOn);
	}

	@Async("applicationTaskExecutor")
	@EventListener(ApplicationReadyEvent.class)
	void atStart() {
		moveAllOn();
	}

	@Scheduled(cron = "${lendloop.waiting.cron}")
	void regularly() {
		moveAllOn();
	}

	void moveAllOn() {
		list.itemsWaitedFor().forEach(this::moveOn);
	}

	// Nothing here may stop the next item or person: the next run tries again.
	void moveOn(Long itemId) {
		Set<Long> failed = new HashSet<>();
		try {
			boolean again = true;
			while (again) {
				again = false;
				for (Long waitingId : list.giveTurns(itemId, failed)) {
					if (list.claimEmail(waitingId) && !announce(waitingId)) {
						list.takeTurnBack(waitingId);
						failed.add(waitingId);
						again = true;
					}
				}
			}
		}
		catch (RuntimeException e) {
			log.warn("Could not move the waiting list of item {} on; trying again next time", itemId, e);
		}
	}

	private boolean announce(Long waitingId) {
		// Read again: the emails before this one may have taken a while.
		WaitingList.Outlook outlook = list.outlook(waitingId).orElse(null);
		if (outlook == null) {
			return true;
		}
		if (!outlook.waiting().canBeTold()) {
			return false;
		}
		if (outlook.waiting().getTurnUntil() == null) {
			// The owner lent it to someone else a moment ago.
			return true;
		}
		return send("that it is their turn", () -> mailer.sendTurn(outlook.waiting(), loans
			.findTaking(List.of(outlook.waiting().getItem().getId()))));
	}

	@Async("applicationTaskExecutor")
	@TransactionalEventListener
	void taken(WaitingList.Taken event) {
		for (Long loanId : event.loanIds()) {
			Loan request = loans.findWithParties(loanId).filter(l -> l.getStatus() == LoanStatus.TAKEN).orElse(null);
			if (request == null || !request.getBorrower().mayBeEmailed(EmailList.REQUESTS)) {
				continue;
			}
			WaitingList.Outlook outlook = list.entryInsteadOf(request).flatMap(list::outlook).orElse(null);
			send("that someone else got what they asked for", () -> mailer.sendTaken(request, outlook));
		}
		for (Long waitingId : event.waitingIds()) {
			list.outlook(waitingId)
				.filter(o -> o.waiting().canBeTold() && o.waiting().getTurnUntil() == null)
				.ifPresent(o -> send("that their turn ended", () -> mailer.sendTurnOver(o)));
		}
	}

	@Async("applicationTaskExecutor")
	@TransactionalEventListener
	void gone(WaitingList.Gone event) {
		event.itemNames().forEach((userId, names) -> {
			AppUser to = users.findById(userId).filter(u -> u.mayBeEmailed(EmailList.REQUESTS)).orElse(null);
			if (to != null) {
				send("that a thing is gone", () -> mailer.sendGone(to, event.ownerName(), names));
			}
		});
	}

	// No ids of people in the log, which may outlive their accounts.
	private boolean send(String what, Runnable email) {
		try {
			email.run();
			return true;
		}
		catch (MailException e) {
			log.warn("Could not tell someone {}: {}", what, Mailer.reason(e));
		}
		catch (RuntimeException e) {
			log.warn("Could not tell someone {}", what, e);
		}
		return false;
	}
}
