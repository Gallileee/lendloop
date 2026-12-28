package io.github.gallileee.lendloop.calendar;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ICalendarTest {

	private static final Instant NOW = Instant.parse("2026-12-24T09:05:07.123Z");

	private static String write(String summary) {
		return ICalendar.write("Due dates", List.of(new ICalendar.Event("loan-1@lendloop.test",
				LocalDate.of(2026, 12, 31), LocalDate.of(2026, 12, 31), summary, "Details")), NOW);
	}

	// What a calendar app reads: folded lines joined again.
	private static String unfolded(String calendar) {
		return calendar.replace("\r\n ", "");
	}

	@Test
	void anEventIsOneWholeDay() {
		assertThat(write("Give “Drill” back to Alex").split("\r\n")).containsExactly(
				"BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Lendloop//Due dates//EN", "X-WR-CALNAME:Due dates",
				"REFRESH-INTERVAL;VALUE=DURATION:PT6H", "X-PUBLISHED-TTL:PT6H",
				"BEGIN:VEVENT", "UID:loan-1@lendloop.test", "DTSTAMP:20261224T090507Z", "LAST-MODIFIED:20261224T090507Z",
				"DTSTART;VALUE=DATE:20261231", "DTEND;VALUE=DATE:20270101",
				"SUMMARY:Give “Drill” back to Alex", "DESCRIPTION:Details", "TRANSP:TRANSPARENT", "END:VEVENT",
				"END:VCALENDAR");
	}

	// RFC 5545 asks for at least one component; a time zone shows nothing in the calendar.
	@Test
	void anEmptyCalendarStillHasAComponent() {
		assertThat(ICalendar.write("Due dates", List.of(), NOW)).contains("BEGIN:VTIMEZONE\r\nTZID:UTC\r\n"
				+ "BEGIN:STANDARD\r\nDTSTART:19700101T000000\r\nTZOFFSETFROM:+0000\r\nTZOFFSETTO:+0000\r\n"
				+ "END:STANDARD\r\nEND:VTIMEZONE\r\nEND:VCALENDAR\r\n");
		assertThat(write("Drill")).doesNotContain("VTIMEZONE");
	}

	@Test
	void typedTextCannotAddLines() {
		for (String lineBreak : List.of("\r\n", "\n", "\r", "\u0085", "\u2028")) {
			assertThat(write("Drill" + lineBreak + "END:VEVENT")).contains("SUMMARY:Drill\\nEND:VEVENT\r\n");
		}
		assertThat(write("a,b;c\\n\td\u0000")).contains("SUMMARY:a\\,b\\;c\\\\n d \r\n");
	}

	@Test
	void longLinesAreFoldedBetweenCharacters() {
		for (String summary : List.of("x".repeat(500), "ž".repeat(200), "a" + "🔧".repeat(100), "x".repeat(67))) {
			String calendar = write(summary);
			assertThat(calendar.split("\r\n")).allSatisfy(line -> {
				assertThat(line.getBytes(StandardCharsets.UTF_8).length).isLessThanOrEqualTo(75);
				assertThat(new String(line.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8)).isEqualTo(line);
			});
			assertThat(unfolded(calendar)).contains("SUMMARY:" + summary + "\r\n");
		}
	}
}
