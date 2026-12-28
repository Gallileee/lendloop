package io.github.gallileee.lendloop.calendar;

import io.github.gallileee.lendloop.group.InviteTokens;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.LoanStatus;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Messages;
import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// A user's due dates as a calendar that calendar apps subscribe to. Those apps can't log in, so the
// link itself is the key: 256 random bits, made only when the user asks for it, and dead as soon as
// they replace it, turn it off or log out everywhere else (AccountSecurityService).
@Service
public class CalendarService {

	private final AppUserRepository users;
	private final LoanService loanService;
	private final InviteTokens tokens;
	private final Messages messages;
	private final Clock clock;
	private final String baseUrl;

	public CalendarService(AppUserRepository users, LoanService loanService, InviteTokens tokens, Messages messages,
			Clock clock, @Value("${lendloop.base-url}") String baseUrl) {
		this.users = users;
		this.loanService = loanService;
		this.tokens = tokens;
		this.messages = messages;
		this.clock = clock;
		this.baseUrl = baseUrl.replaceAll("/+$", "");
	}

	@Transactional(readOnly = true)
	public Optional<String> linkOf(Long userId) {
		return users.findCalendarToken(userId).map(token -> baseUrl + "/calendar/" + token + ".ics");
	}

	// The first link, or a new one instead of the old, which stops working.
	@Transactional
	public void makeLink(Long userId) {
		users.setCalendarToken(userId, tokens.next());
	}

	@Transactional
	public void turnOff(Long userId) {
		users.setCalendarToken(userId, null);
	}

	// The calendar behind a link: what the user has borrowed and lent out right now, on its due date, and
	// what is reserved, over its days, in the language
	// of their emails. Empty if nobody has that link.
	@Transactional(readOnly = true)
	public Optional<String> calendarFor(String token) {
		return users.findByCalendarToken(token).map(this::write);
	}

	private String write(AppUser user) {
		Locale locale = user.getLocale();
		LoanService.Active active = loanService.activeOf(user.getId());
		List<ICalendar.Event> events = new ArrayList<>();
		for (Loan loan : active.borrowed()) {
			events.add(event(loan, messages.in(locale, "calendar.giveBack", loan.getItem().getName(),
					loan.getItem().getOwner().getDisplayName()), locale));
		}
		for (Loan loan : active.lentOut()) {
			events.add(event(loan, messages.in(locale, "calendar.comesBack", loan.getItem().getName(),
					loan.getBorrowerDisplayName()), locale));
		}
		for (Loan loan : active.reserved()) {
			events.add(event(loan, messages.in(locale, "calendar.reserved", loan.getItem().getName(),
					loan.getItem().getOwner().getDisplayName()), locale));
		}
		for (Loan loan : active.promised()) {
			events.add(event(loan, messages.in(locale, "calendar.promised", loan.getItem().getName(),
					loan.getBorrowerDisplayName()), locale));
		}
		return ICalendar.write(messages.in(locale, "calendar.name"), events, clock.instant());
	}

	private ICalendar.Event event(Loan loan, String summary, Locale locale) {
		// Unique across servers and the same on every fetch, so the event isn't duplicated.
		String uid = "loan-" + loan.getId() + "@" + URI.create(baseUrl).getHost();
		LocalDate from = loan.getStatus() == LoanStatus.RESERVED ? loan.getStartDate() : loan.getDueDate();
		return new ICalendar.Event(uid, from, loan.getDueDate(), summary,
				messages.in(locale, "calendar.details", baseUrl + "/loans"));
	}
}
