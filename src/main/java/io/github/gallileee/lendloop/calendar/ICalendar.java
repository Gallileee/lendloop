package io.github.gallileee.lendloop.calendar;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;

// Writes all-day events in the iCalendar format (RFC 5545), the one Google Calendar, Outlook and
// Apple Calendar subscribe to.
final class ICalendar {

	// "basic" ISO dates: 20261224.
	private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;
	private static final DateTimeFormatter MOMENT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
		.withZone(ZoneOffset.UTC);
	private static final int MAX_LINE_BYTES = 75;

	// changedAt: when the event got its current content.
	record Event(String uid, LocalDate day, Instant changedAt, String summary, String description) {
	}

	private ICalendar() {
	}

	static String write(String name, List<Event> events) {
		StringBuilder out = new StringBuilder();
		line(out, "BEGIN:VCALENDAR");
		line(out, "VERSION:2.0");
		line(out, "PRODID:-//Lendloop//Due dates//EN");
		line(out, "X-WR-CALNAME:" + text(name));
		// How often to look for changes: the standard property and the one Outlook reads.
		line(out, "REFRESH-INTERVAL;VALUE=DURATION:PT6H");
		line(out, "X-PUBLISHED-TTL:PT6H");
		for (Event event : events) {
			line(out, "BEGIN:VEVENT");
			line(out, "UID:" + event.uid());
			line(out, "DTSTAMP:" + MOMENT.format(event.changedAt()));
			line(out, "DTSTART;VALUE=DATE:" + DAY.format(event.day()));
			line(out, "DTEND;VALUE=DATE:" + DAY.format(event.day().plusDays(1)));
			line(out, "SUMMARY:" + text(event.summary()));
			line(out, "DESCRIPTION:" + text(event.description()));
			// Doesn't make the day look busy.
			line(out, "TRANSP:TRANSPARENT");
			line(out, "END:VEVENT");
		}
		line(out, "END:VCALENDAR");
		return out.toString();
	}

	// Names are typed by users: a line break in one must not start a new property.
	static String text(String value) {
		return value.replaceAll("\\R", "\n")
			.replaceAll("[\\p{Cntrl}&&[^\n]]", " ")
			.replace("\\", "\\\\")
			.replace(";", "\\;")
			.replace(",", "\\,")
			.replace("\n", "\\n");
	}

	// Lines end with CRLF and have at most 75 bytes; a longer one goes on after a line break and a
	// space. Split between characters, never inside one ("č" is two bytes).
	private static void line(StringBuilder out, String content) {
		int bytes = 0;
		for (int i = 0; i < content.length();) {
			int codePoint = content.codePointAt(i);
			String character = Character.toString(codePoint);
			int size = character.getBytes(StandardCharsets.UTF_8).length;
			if (bytes + size > MAX_LINE_BYTES) {
				out.append("\r\n ");
				bytes = 1;
			}
			out.append(character);
			bytes += size;
			i += Character.charCount(codePoint);
		}
		out.append("\r\n");
	}
}
