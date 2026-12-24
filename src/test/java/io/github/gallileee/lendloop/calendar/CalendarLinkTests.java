package io.github.gallileee.lendloop.calendar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import java.net.URI;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// Alex lends a drill to Sam and a book to Grandma, who isn't on Lendloop. Kim has nothing to do with it.
class CalendarLinkTests extends WebTest {

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	GroupService groupService;

	@Autowired
	LoanService loanService;

	@Autowired
	CalendarService calendars;

	@Autowired
	Dates dates;

	AppUser alex;
	AppUser sam;
	AppUser kim;
	Loan drill;
	LocalDate due;

	@BeforeEach
	void setUp() {
		alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}x"));
		sam = users.save(new AppUser("sam@example.com", "Sam", "{noop}x"));
		kim = users.save(new AppUser("kim@example.com", "Kim", "{noop}x"));
		GroupForm form = new GroupForm();
		form.setName("Flat 4B");
		AppGroup flat = groupService.create(alex.getId(), form);
		groupService.join(flat.getInviteToken(), sam.getId());
		due = dates.today().plusDays(7);
		Item item = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		Loan asked = loanService.request(item.getId(), sam.getId(), null);
		drill = loanService.approve(asked.getId(), alex.getId(), due);
		Item book = items.save(new Item(alex, "Dune", null, Category.BOOK, false));
		loanService.lendToOutsider(book.getId(), alex.getId(), "Grandma", due.plusDays(1));
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	// Makes a link and returns its path.
	private String linkFor(AppUser user) throws Exception {
		mvc.perform(post("/settings/calendar").with(as(user)).with(csrf()))
			.andExpect(redirectedUrl("/settings#calendar"));
		String link = calendars.linkOf(user.getId()).orElseThrow();
		assertThat(link).matches("https://lendloop\\.test/calendar/[A-Za-z0-9_-]{43}\\.ics");
		return URI.create(link).getPath();
	}

	// Fetched the way a calendar app does it, without a login.
	private String fetch(String path) throws Exception {
		return mvc.perform(get(path))
			.andExpect(status().isOk())
			.andExpect(content().contentType("text/calendar;charset=UTF-8"))
			.andExpect(request().sessionAttributeDoesNotExist("SPRING_SECURITY_CONTEXT"))
			.andReturn().getResponse().getContentAsString().replace("\r\n ", "");
	}

	private static String day(LocalDate date) {
		return "DTSTART;VALUE=DATE:" + date.format(DateTimeFormatter.BASIC_ISO_DATE) + "\r\n";
	}

	@Test
	void bothSidesSeeTheirOwnDueDates() throws Exception {
		assertThat(fetch(linkFor(alex)))
			.contains("UID:loan-" + drill.getId() + "@lendloop.test\r\n", day(due),
					"SUMMARY:“Drill” is due back from Sam\r\n", day(due.plusDays(1)),
					"SUMMARY:“Dune” is due back from Grandma\r\n", "DESCRIPTION:Your loans: https://lendloop.test/loans\r\n");
		assertThat(fetch(linkFor(sam))).contains(day(due), "SUMMARY:Give “Drill” back to Alex\r\n")
			.doesNotContain("Dune", "Grandma");
		assertThat(fetch(linkFor(kim))).contains("X-WR-CALNAME:Lendloop due dates").doesNotContain("BEGIN:VEVENT");
	}

	@Test
	void aReturnedLoanLeavesTheCalendar() throws Exception {
		String path = linkFor(sam);
		loanService.markReturned(drill.getId(), alex.getId());
		assertThat(fetch(path)).doesNotContain("BEGIN:VEVENT");
	}

	@Test
	void itIsInTheLanguageOfTheUsersEmails() throws Exception {
		sam.changeLanguage(Locale.forLanguageTag("cs"));
		users.save(sam);
		assertThat(fetch(linkFor(sam))).contains("SUMMARY:Vrátit „Drill“ (půjčuje Alex)\r\n");
	}

	@Test
	void aReplacedOrTurnedOffLinkIsNotFound() throws Exception {
		String first = linkFor(alex);
		String second = linkFor(alex);
		assertThat(second).isNotEqualTo(first);
		mvc.perform(get(first)).andExpect(status().isNotFound());
		fetch(second);

		mvc.perform(post("/settings/calendar/off").with(as(alex)).with(csrf()))
			.andExpect(redirectedUrl("/settings#calendar"));
		mvc.perform(get(second)).andExpect(status().isNotFound());
		assertThat(calendars.linkOf(alex.getId())).isEmpty();
	}

	@Test
	void savingOtherSettingsDoesNotBringAnOldLinkBack() throws Exception {
		String first = linkFor(alex);
		AppUser loadedBefore = users.findById(alex.getId()).orElseThrow();
		String second = linkFor(alex);
		users.save(loadedBefore);
		mvc.perform(get(first)).andExpect(status().isNotFound());
		fetch(second);
	}

	@Test
	void loggingOutEverywhereTurnsTheLinkOffAndAPasswordChangeSaysItDoesNot() throws Exception {
		String path = linkFor(alex);
		mvc.perform(get("/settings").with(as(alex)))
			.andExpect(content().string(containsString("Changing your password doesn&#39;t turn it off.")))
			.andExpect(content().string(containsString("This also turns off your calendar link.")));
		mvc.perform(post("/settings/sessions").with(as(alex)).with(csrf())).andExpect(redirectedUrl("/settings"));
		mvc.perform(get(path)).andExpect(status().isNotFound());
	}

	// Calendar apps may keep the old text of an event that doesn't say it is newer.
	@Test
	void aRenamedItemMakesANewerEvent() throws Exception {
		String path = linkFor(sam);
		jdbc.update("update loan set decided_at = timestamp with time zone '2026-01-01 00:00:00+00'");
		jdbc.update("update item set name = 'Hammer drill' where name = 'Drill'");
		String fetchedAfter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").format(ZonedDateTime.now(ZoneOffset.UTC));
		String calendar = fetch(path);
		assertThat(calendar).contains("Hammer drill");
		for (String property : new String[] { "DTSTAMP:", "LAST-MODIFIED:" }) {
			assertThat(calendar.split(property)[1].substring(0, 16)).as(property).isGreaterThanOrEqualTo(fetchedAfter);
		}
	}

	@Test
	void searchEnginesAreToldToStayAway() throws Exception {
		mvc.perform(get(linkFor(alex))).andExpect(header().string("X-Robots-Tag", "noindex"));
	}

	@Test
	void guessesAreNotFound() throws Exception {
		for (String guess : new String[] { "null", "1", "' or 1=1", alex.getId().toString(), "A".repeat(43),
				"A".repeat(5000) }) {
			mvc.perform(get("/calendar/{token}.ics", guess)).andExpect(status().isNotFound());
		}
	}

	@Test
	void aLinkDiesWithTheAccount() throws Exception {
		String path = linkFor(kim);
		users.delete(kim);
		mvc.perform(get(path)).andExpect(status().isNotFound());
	}

	@Test
	void changingTheLinkNeedsALoginAndACsrfToken() throws Exception {
		String path = linkFor(alex);
		for (String action : new String[] { "/settings/calendar", "/settings/calendar/off" }) {
			mvc.perform(post(action).with(csrf())).andExpect(redirectedUrl("/login"));
			mvc.perform(post(action).with(as(alex))).andExpect(status().isForbidden());
		}
		fetch(path);
	}

	@Test
	void settingsShowsOnlyMyLinkAndLoansLeadsThere() throws Exception {
		mvc.perform(get("/settings").with(as(alex)))
			.andExpect(content().string(containsString("Make a calendar link")))
			.andExpect(content().string(not(containsString("calendar-url"))));
		String path = linkFor(alex);
		mvc.perform(get("/settings").with(as(alex)))
			.andExpect(content().string(containsString("value=\"https://lendloop.test" + path + "\"")));
		mvc.perform(get("/settings").with(as(sam))).andExpect(content().string(not(containsString(path))));

		mvc.perform(get("/loans").with(as(alex)))
			.andExpect(content().string(containsString("href=\"/settings#calendar\"")));
		mvc.perform(get("/loans").with(as(kim)))
			.andExpect(content().string(not(containsString("/settings#calendar"))));
	}
}
