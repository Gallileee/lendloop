package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.user.UnsubscribeLinks;
import io.github.gallileee.lendloop.web.Dates;
import io.github.gallileee.lendloop.web.Messages;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.stereotype.Component;

// Writes the reminder and borrow-request emails, in the recipient's language; Mailer sends them (or logs them when no mail server is set).
@Component
class ReminderMailer {

	private final Mailer mailer;
	private final Dates dates;
	private final Messages messages;
	private final UnsubscribeLinks unsubscribeLinks;
	private final String loansUrl;
	private final String settingsUrl;

	ReminderMailer(Mailer mailer, Dates dates, Messages messages, UnsubscribeLinks unsubscribeLinks,
			@Value("${lendloop.base-url}") String baseUrl) {
		this.mailer = mailer;
		this.dates = dates;
		this.messages = messages;
		this.unsubscribeLinks = unsubscribeLinks;
		String base = baseUrl.replaceAll("/+$", "");
		this.loansUrl = base + "/loans";
		this.settingsUrl = base + "/settings";
	}

	// One email, before it becomes a MIME message. `unsubscribeUrl` turns off exactly this kind of
	// email, for exactly this recipient.
	record Email(String to, String subject, String text, String unsubscribeUrl) {
	}

	void send(Loan loan, ReminderKind kind, LocalDate today) throws MailException {
		deliver(write(loan, kind, today));
	}

	void sendOwnerNotice(Loan loan, LocalDate today) throws MailException {
		deliver(writeOwnerNotice(loan, today));
	}

	void sendOwnerReminder(Loan loan, ReminderKind kind, LocalDate today) throws MailException {
		deliver(writeOwnerReminder(loan, kind, today));
	}

	// lentNow: as below.
	void sendPickupReminder(Loan loan, Loan lentNow) throws MailException {
		deliver(writePickupReminder(loan, lentNow));
	}

	// lentNow: who has the thing now, if it isn't back yet; otherwise null.
	void sendHandOverReminder(Loan loan, Loan lentNow) throws MailException {
		deliver(writeHandOverReminder(loan, lentNow));
	}

	void sendRequestEmail(Loan loan, RequestEvent.Kind kind) throws MailException {
		deliver(writeRequestEmail(loan, kind));
	}

	void sendRequestDigest(AppUser to, List<Loan> requests) throws MailException {
		deliver(writeRequestDigest(to, requests));
	}

	void sendLapseDigest(AppUser to, List<RequestEmails.Lapse> lapses) throws MailException {
		deliver(writeLapseDigest(to, lapses));
	}

	void sendTurn(Waiting waiting, List<Loan> taking) throws MailException {
		deliver(writeTurn(waiting, taking));
	}

	// outlook: their new place in the line, or null if they have none.
	void sendTaken(Loan request, WaitingList.Outlook outlook) throws MailException {
		deliver(writeTaken(request, outlook));
	}

	void sendTurnOver(WaitingList.Outlook outlook) throws MailException {
		deliver(writeTurnOver(outlook));
	}

	void sendGone(AppUser to, String ownerName, List<String> itemNames) throws MailException {
		deliver(writeGone(to, ownerName, itemNames));
	}

	private void deliver(Email mail) {
		mailer.send(mail.to(), mail.subject(), mail.text(), mail.unsubscribeUrl());
	}

	Email write(Loan loan, ReminderKind kind, LocalDate today) {
		AppUser to = loan.getBorrower();
		Locale lang = to.getLocale();
		// Item and user names are user input; control characters (e.g. a line break) in a
		// subject could start a new mail header.
		String item = singleLine(loan.getItem().getName());
		String owner = singleLine(loan.getItem().getOwner().getDisplayName());
		String due = dates.format(loan.getDueDate(), lang);

		String subject;
		String body;
		if (kind == ReminderKind.DUE_TOMORROW) {
			subject = messages.in(lang, "mail.dueTomorrow.subject", item);
			body = messages.in(lang, "mail.dueTomorrow.body", item, owner, due);
		}
		else {
			subject = messages.in(lang, "mail.overdue.subject", item, due);
			body = messages.in(lang, "mail.overdue.body", item, owner, due, daysLate(loan, today, lang));
		}
		return mail(to, EmailList.BORROWED, subject, body);
	}

	Email writeOwnerNotice(Loan loan, LocalDate today) {
		AppUser to = loan.getItem().getOwner();
		Locale lang = to.getLocale();
		String item = singleLine(loan.getItem().getName());
		String borrower = singleLine(loan.getBorrowerDisplayName());
		String due = dates.format(loan.getDueDate(), lang);
		String subject = messages.in(lang, "mail.ownerOverdue.subject", item, borrower);
		String body = messages.in(lang, "mail.ownerNotice.body", item, borrower, due, daysLate(loan, today, lang));
		return mail(to, EmailList.LENT, subject, body);
	}

	// For a loan to someone outside the app: the reminder the borrower would get, sent to the
	// owner instead, because only the owner can pass it on.
	Email writeOwnerReminder(Loan loan, ReminderKind kind, LocalDate today) {
		AppUser to = loan.getItem().getOwner();
		Locale lang = to.getLocale();
		String item = singleLine(loan.getItem().getName());
		String borrower = singleLine(loan.getBorrowerDisplayName());
		String due = dates.format(loan.getDueDate(), lang);

		String subject;
		String body;
		if (kind == ReminderKind.DUE_TOMORROW) {
			subject = messages.in(lang, "mail.ownerReminder.dueTomorrow.subject", item, borrower);
			body = messages.in(lang, "mail.ownerReminder.dueTomorrow.body", item, borrower, due);
		}
		else {
			subject = messages.in(lang, "mail.ownerOverdue.subject", item, borrower);
			body = messages.in(lang, "mail.ownerReminder.overdue.body", item, borrower, due,
					daysLate(loan, today, lang));
		}
		return mail(to, EmailList.LENT, subject, body);
	}

	// The day before a reservation begins (or on it): to its borrower,
	Email writePickupReminder(Loan loan, Loan lentNow) {
		AppUser to = loan.getBorrower();
		Locale lang = to.getLocale();
		String item = singleLine(loan.getItem().getName());
		String owner = singleLine(loan.getItem().getOwner().getDisplayName());
		String from = dates.format(loan.getStartDate(), lang);
		String until = dates.format(loan.getDueDate(), lang);
		String subject = messages.in(lang, "mail.pickup.subject", item, from);
		if (lentNow != null && lentNow.isBorrowedBy(to.getId())) {
			return mail(to, EmailList.BORROWED, subject, messages.in(lang, "mail.pickup.keep", item, owner, from, until));
		}
		// Not who has it: they may share no group.
		String stillOut = lentNow == null ? "" : messages.in(lang, "mail.pickup.stillOut", owner);
		return mail(to, EmailList.BORROWED, subject,
				messages.in(lang, "mail.pickup.body", item, owner, from, until, stillOut));
	}

	// and to the owner, who may still have to get the thing back from someone else.
	Email writeHandOverReminder(Loan loan, Loan lentNow) {
		AppUser to = loan.getItem().getOwner();
		Locale lang = to.getLocale();
		String item = singleLine(loan.getItem().getName());
		String borrower = singleLine(loan.getBorrowerDisplayName());
		String from = dates.format(loan.getStartDate(), lang);
		if (lentNow != null && lentNow.isBorrowedBy(loan.getBorrower().getId())) {
			return mail(to, EmailList.LENT, messages.in(lang, "mail.handOver.subject", borrower, item, from),
					messages.in(lang, "mail.handOver.keep", borrower, item, from, dates.format(loan.getDueDate(), lang)));
		}
		String stillOut = lentNow == null ? "" : messages.in(lang, "mail.handOver.stillOut",
				singleLine(lentNow.getBorrowerDisplayName()), dates.format(lentNow.getDueDate(), lang));
		return mail(to, EmailList.LENT, messages.in(lang, "mail.handOver.subject", borrower, item, from),
				messages.in(lang, "mail.handOver.body", borrower, item, from, dates.format(loan.getDueDate(), lang),
						stillOut));
	}

	// A new request goes to the owner, with the borrower's message, and so do its withdrawal and
	// its lapse when the borrower caused it; an answer, or a lapse the owner caused, goes to the
	// borrower.
	Email writeRequestEmail(Loan loan, RequestEvent.Kind kind) {
		String item = singleLine(loan.getItem().getName());
		String owner = singleLine(loan.getItem().getOwner().getDisplayName());
		if (loan.wasReserved() && kind != RequestEvent.Kind.APPROVED && loan.getStatus() != LoanStatus.ACTIVE) {
			return writeReservationEmail(loan, kind, item, owner);
		}
		if (kind.toOwner()) {
			AppUser to = loan.getItem().getOwner();
			Locale lang = to.getLocale();
			String borrower = singleLine(loan.getBorrowerDisplayName());
			if (kind == RequestEvent.Kind.LAPSED_TO_OWNER) {
				return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.lapsedOwner.subject", borrower, item),
						messages.in(lang, "mail.lapsedOwner.body", borrower, item));
			}
			if (kind == RequestEvent.Kind.DELETED_TO_OWNER) {
				return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.lapsedOwner.subject", borrower, item),
						messages.in(lang, "mail.deletedOwner.body", borrower, item));
			}
			if (kind == RequestEvent.Kind.EXTENSION_ASKED) {
				String note = loan.getExtensionNote() == null ? ""
						: messages.in(lang, "mail.request.message", singleLine(loan.getExtensionNote()));
				return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.extensionAsked.subject", borrower, item),
						messages.in(lang, "mail.extensionAsked.body", borrower, item,
								dates.format(loan.getExtensionDueDate(), lang), dates.format(loan.getDueDate(), lang),
								note));
			}
			if (kind == RequestEvent.Kind.WITHDRAWN) {
				return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.withdrawn.subject", borrower, item),
						messages.in(lang, "mail.withdrawn.body", borrower, item));
			}
			// One line, so a message can't fake the footer with its own "Stop them:" link.
			String message = loan.getMessage() == null ? ""
					: messages.in(lang, "mail.request.message", singleLine(loan.getMessage()));
			if (loan.isForDays()) {
				String days = dates.format(loan.getStartDate(), loan.getDueDate(), lang);
				return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.request.subject", borrower, item),
						messages.in(lang, "mail.requestDays.body", borrower, item, days, message));
			}
			return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.request.subject", borrower, item),
					messages.in(lang, "mail.request.body", borrower, item, message));
		}
		AppUser to = loan.getBorrower();
		Locale lang = to.getLocale();
		if (kind == RequestEvent.Kind.LAPSED_TO_BORROWER) {
			return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.lapsedBorrower.subject", owner, item),
					messages.in(lang, "mail.lapsedBorrower.body", owner, item));
		}
		if (kind == RequestEvent.Kind.DELETED_TO_BORROWER) {
			return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.lapsedBorrower.subject", owner, item),
					messages.in(lang, "mail.deletedBorrower.body", owner, item));
		}
		if (kind == RequestEvent.Kind.EXTENSION_ACCEPTED || kind == RequestEvent.Kind.EXTENSION_DECLINED) {
			String text = kind == RequestEvent.Kind.EXTENSION_ACCEPTED ? "mail.extensionAccepted" : "mail.extensionDeclined";
			String due = dates.format(loan.getDueDate(), lang);
			return mail(to, EmailList.REQUESTS, messages.in(lang, text + ".subject", owner, item, due),
					messages.in(lang, text + ".body", owner, item, due));
		}
		if (kind == RequestEvent.Kind.APPROVED) {
			String due = dates.format(loan.getDueDate(), lang);
			return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.approved.subject", owner, item),
					messages.in(lang, "mail.approved.body", owner, item, due));
		}
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.declined.subject", owner, item),
				messages.in(lang, "mail.declined.body", owner, item));
	}

	// What becomes of a request once the owner has agreed to its days.
	private Email writeReservationEmail(Loan loan, RequestEvent.Kind kind, String item, String owner) {
		AppUser to = kind.toOwner() ? loan.getItem().getOwner() : loan.getBorrower();
		Locale lang = to.getLocale();
		String days = dates.format(loan.getStartDate(), loan.getDueDate(), lang);
		String other = kind.toOwner() ? singleLine(loan.getBorrowerDisplayName()) : owner;
		String text = switch (kind) {
			case RESERVED -> "mail.reserved";
			case CALLED_OFF -> "mail.calledOff";
			case WITHDRAWN -> "mail.reservationWithdrawn";
			case LAPSED_TO_OWNER -> "mail.reservationLapsedOwner";
			case LAPSED_TO_BORROWER -> "mail.reservationLapsedBorrower";
			case DELETED_TO_OWNER -> "mail.reservationDeletedOwner";
			case DELETED_TO_BORROWER -> "mail.reservationDeletedBorrower";
			default -> throw new IllegalArgumentException("No email about a reservation for " + kind);
		};
		return mail(to, EmailList.REQUESTS, messages.in(lang, text + ".subject", other, item, days),
				messages.in(lang, text + ".body", other, item, days));
	}

	// Several requests one leave, removal or deletion closed, for the same person. After a deleted
	// account they are all with the one person who left, and the email says that instead of "you no
	// longer share a group", without suggesting to ask them directly. One line each
	// (they can be the owner on some and the borrower on others, after a group is deleted), then
	// the advice for each role that appears. A single closed request uses writeRequestEmail.
	Email writeLapseDigest(AppUser to, List<RequestEmails.Lapse> lapses) {
		Locale lang = to.getLocale();
		StringBuilder lines = new StringBuilder();
		boolean asOwner = false;
		boolean asBorrower = false;
		String leftLendloop = null;
		for (RequestEmails.Lapse lapse : lapses) {
			Loan loan = lapse.loan();
			String item = singleLine(loan.getItem().getName());
			boolean toOwner = lapse.kind().toOwner();
			String other = singleLine(
					toOwner ? loan.getBorrowerDisplayName() : loan.getItem().getOwner().getDisplayName());
			if (toOwner) {
				asOwner = true;
				lines.append(loan.wasReserved()
						? messages.in(lang, "mail.lapsedDigest.ownerReservation", other, item,
								dates.format(loan.getStartDate(), loan.getDueDate(), lang))
						: messages.in(lang, "mail.lapsedDigest.ownerLine", other, item));
			}
			else {
				asBorrower = true;
				lines.append(loan.wasReserved()
						? messages.in(lang, "mail.lapsedDigest.borrowerReservation", other, item,
								dates.format(loan.getStartDate(), loan.getDueDate(), lang))
						: messages.in(lang, "mail.lapsedDigest.borrowerLine", other, item));
			}
			if (lapse.kind() == RequestEvent.Kind.DELETED_TO_OWNER
					|| lapse.kind() == RequestEvent.Kind.DELETED_TO_BORROWER) {
				leftLendloop = other;
			}
			lines.append('\n');
		}
		List<String> advice = new ArrayList<>();
		if (asOwner) {
			advice.add(messages.in(lang, "mail.lapsedDigest.ownerAdvice"));
		}
		if (asBorrower) {
			advice.add(messages.in(lang, leftLendloop == null ? "mail.lapsedDigest.borrowerAdvice"
					: "mail.deletedDigest.borrowerAdvice"));
		}
		String list = lines.toString().stripTrailing();
		String intro = leftLendloop == null ? messages.in(lang, "mail.lapsedDigest.intro", list)
				: messages.in(lang, "mail.deletedDigest.intro", list, leftLendloop);
		String body = intro + "\n\n" + String.join(" ", advice);
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.lapsedDigest.subject", lapses.size()), body);
	}

	// Several new requests for one owner who chose one email a day (RequestDigestJob): a line
	// each, with the borrower's message on the same line. A single request uses writeRequestEmail.
	Email writeRequestDigest(AppUser to, List<Loan> requests) {
		Locale lang = to.getLocale();
		List<String> lines = new ArrayList<>();
		for (Loan loan : requests) {
			String borrower = singleLine(loan.getBorrowerDisplayName());
			String item = singleLine(loan.getItem().getName());
			if (loan.isForDays()) {
				item = messages.in(lang, "mail.requestDigest.itemForDays", item,
						dates.format(loan.getStartDate(), loan.getDueDate(), lang));
			}
			lines.add(loan.getMessage() == null ? messages.in(lang, "mail.requestDigest.line", borrower, item)
					: messages.in(lang, "mail.requestDigest.lineWithMessage", borrower, item,
							singleLine(loan.getMessage())));
		}
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.requestDigest.subject", requests.size()),
				messages.in(lang, "mail.requestDigest.intro", String.join("\n", lines)));
	}

	// The emails to people on the waiting list. None says who has the thing or who else waits: they may share
	// no group with that person.

	Email writeTurn(Waiting waiting, List<Loan> taking) {
		AppUser to = waiting.getUser();
		Locale lang = to.getLocale();
		String item = singleLine(waiting.getItem().getName());
		String owner = singleLine(waiting.getItem().getOwner().getDisplayName());
		String until = dates.format(waiting.getTurnUntil(), lang);
		if (waiting.isForDays()) {
			Days days = waiting.needed(dates.today());
			String text = dates.format(days.from(), days.until(), lang);
			return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.turnDays.subject", item, text),
					messages.in(lang, "mail.turnDays.body", item, owner, text) + turnAdvice(lang, owner, until));
		}
		// "As soon as it is free" can end soon.
		String reserved = taking.stream()
			.filter(l -> l.getStatus() == LoanStatus.RESERVED && !l.getDueDate().isBefore(dates.today()))
			.map(l -> dates.format(l.getStartDate(), l.getDueDate(), lang))
			.collect(Collectors.joining(", "));
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.turn.subject", item),
				messages.in(lang, "mail.turn.body", item, owner)
						+ (reserved.isEmpty() ? "" : " " + messages.in(lang, "mail.turn.reserved", reserved))
						+ turnAdvice(lang, owner, until));
	}

	private String turnAdvice(Locale lang, String owner, String until) {
		return "\n\n" + messages.in(lang, "mail.turn.advice", owner, until);
	}

	// Someone else got what they asked for.
	Email writeTaken(Loan request, WaitingList.Outlook outlook) {
		AppUser to = request.getBorrower();
		Locale lang = to.getLocale();
		String item = singleLine(request.getItem().getName());
		String owner = singleLine(request.getItem().getOwner().getDisplayName());
		String what = request.isForDays()
				? messages.in(lang, "mail.takenDays.body", item, owner,
						dates.format(request.getStartDate(), request.getDueDate(), lang))
				: messages.in(lang, "mail.taken.body", item, owner);
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.taken.subject", item),
				what + (outlook == null ? "" : "\n\n" + messages.in(lang, "mail.taken.inLine") + otherDays(outlook, lang)));
	}

	// They were told it was their turn, and then the owner lent it to someone else.
	Email writeTurnOver(WaitingList.Outlook outlook) {
		AppUser to = outlook.waiting().getUser();
		Locale lang = to.getLocale();
		String item = singleLine(outlook.waiting().getItem().getName());
		String owner = singleLine(outlook.waiting().getItem().getOwner().getDisplayName());
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.turnOver.subject", item),
				messages.in(lang, "mail.turnOver.body", item, owner) + otherDays(outlook, lang));
	}

	private String otherDays(WaitingList.Outlook outlook, Locale lang) {
		if (outlook.free().isEmpty()) {
			return "";
		}
		LocalDate last = dates.today().plusDays(LoanService.MAX_LOAN_DAYS);
		String free = outlook.free().stream()
			.map(d -> d.until().equals(last) ? messages.in(lang, "waiting.freeFrom", dates.format(d.from(), lang))
					: dates.format(d.from(), d.until(), lang))
			.collect(Collectors.joining(", "));
		return "\n\n" + messages.in(lang, "mail.otherDays", free) + (outlook.other() == null ? "" : " "
				+ messages.in(lang, "mail.otherDays.ask", dates.format(outlook.other().from(), outlook.other().until(), lang)));
	}

	// The owner stopped lending it, deleted it or deleted their account.
	Email writeGone(AppUser to, String ownerName, List<String> itemNames) {
		Locale lang = to.getLocale();
		String owner = singleLine(ownerName);
		String names = itemNames.stream()
			.map(name -> messages.in(lang, "mail.quoted", singleLine(name)))
			.collect(Collectors.joining(", "));
		return mail(to, EmailList.REQUESTS, messages.in(lang, "mail.gone.subject", owner, names),
				messages.in(lang, "mail.gone.body", owner, names));
	}

	// Every email ends with a one-click link that turns off this kind of email, and a link to
	// the Settings page.
	private Email mail(AppUser to, EmailList list, String subject, String body) {
		Locale lang = to.getLocale();
		String unsubscribeUrl = unsubscribeLinks.urlFor(to.getId(), list);
		String text = messages.in(lang, "mail.greeting", singleLine(to.getDisplayName())) + "\n\n" + body + "\n\n"
				+ messages.in(lang, "mail.loansLink", loansUrl) + "\n\n" + messages.in(lang, "mail.signature")
				+ "\n--\n"
				+ messages.in(lang, "mail.footer", messages.in(lang, list.getMessageCode()), unsubscribeUrl,
						settingsUrl)
				+ "\n";
		return new Email(to.getEmail(), subject, text, unsubscribeUrl);
	}

	private String daysLate(Loan loan, LocalDate today, Locale lang) {
		return messages.in(lang, "mail.daysAgo", ChronoUnit.DAYS.between(loan.getDueDate(), today));
	}

	private static String singleLine(String text) {
		return Mailer.singleLine(text);
	}
}
