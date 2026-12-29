package io.github.gallileee.lendloop.web;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.stereotype.Component;

// Dates for the pages and emails: "17 Nov 2026" or "17. 11. 2026". local() follows the page
// language; emails pass the recipient's language to format(date, locale).
// Thymeleaf's #temporals isn't used because it follows any browser locale, not only the
// languages the pages exist in. "Today" is in the server's time zone until users can choose.
@Component("dates")
public class Dates {

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
	private static final DateTimeFormatter DAY_CS = DateTimeFormatter.ofPattern("d. M. yyyy", LanguageResolver.CZECH);
	private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.ENGLISH);
	private static final DateTimeFormatter TIME_CS = DateTimeFormatter.ofPattern("d. M. yyyy H:mm", LanguageResolver.CZECH);

	private final Clock clock;

	public Dates(Clock clock) {
		this.clock = clock;
	}

	public LocalDate today() {
		return LocalDate.now(clock.withZone(ZoneId.systemDefault()));
	}

	// The day a moment falls on in the server's time zone.
	public LocalDate day(Instant instant) {
		return LocalDate.ofInstant(instant, ZoneId.systemDefault());
	}

	// A moment with nothing left of it but its day.
	public Instant startOfDay(Instant instant) {
		return day(instant).atStartOfDay(ZoneId.systemDefault()).toInstant();
	}

	public String format(LocalDate date) {
		return format(date, Locale.ENGLISH);
	}

	// In a given language, e.g. the recipient's in an email.
	public String format(LocalDate date, Locale locale) {
		if (date == null) {
			return "";
		}
		return LanguageResolver.CZECH.equals(locale) ? DAY_CS.format(date) : DAY.format(date);
	}

	// Days from the first to the last: "10 Jul 2027 – 20 Jul 2027", or just the one.
	public String format(LocalDate from, LocalDate until, Locale locale) {
		return from.equals(until) ? format(from, locale) : format(from, locale) + " – " + format(until, locale);
	}

	public String local(LocalDate from, LocalDate until) {
		return from.equals(until) ? local(from) : local(from) + " – " + local(until);
	}

	// In the current request's language; English outside a request (scheduled jobs).
	public String local(LocalDate date) {
		if (date == null) {
			return "";
		}
		return czech() ? DAY_CS.format(date) : DAY.format(date);
	}

	// A moment in the server's time zone: "10 Nov 2026, 14:30" or "10. 11. 2026 14:30".
	public String localDateTime(Instant instant) {
		if (instant == null) {
			return "";
		}
		LocalDateTime time = LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
		return czech() ? TIME_CS.format(time) : TIME.format(time);
	}

	// The same in a given language, for emails.
	public String format(Instant instant, Locale locale) {
		LocalDateTime time = LocalDateTime.ofInstant(instant, ZoneId.systemDefault());
		return LanguageResolver.CZECH.equals(locale) ? TIME_CS.format(time) : TIME.format(time);
	}

	private static boolean czech() {
		LocaleContext context = LocaleContextHolder.getLocaleContext();
		return context != null && LanguageResolver.CZECH.equals(context.getLocale());
	}
}
