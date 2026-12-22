package io.github.gallileee.lendloop.item;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanRepository;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import jakarta.persistence.EntityManagerFactory;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// The loan history of one item. Alex owns the drill; Sam is in Alex's group and has borrowed it.
class ItemHistoryTests extends WebTest {

	private static final LocalDate LENT = LocalDate.of(2026, 3, 2);
	private static final LocalDate DUE = LocalDate.of(2026, 3, 10);

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	LoanRepository loans;

	@Autowired
	GroupService groupService;

	@Autowired
	EntityManagerFactory entityManagers;

	@Autowired
	Dates dates;

	AppUser alex;
	AppUser sam;
	Item drill;

	@BeforeEach
	void setUp() {
		alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}x"));
		sam = users.save(new AppUser("sam@example.com", "Sam", "{noop}x"));
		GroupForm form = new GroupForm();
		form.setName("Flat 4B");
		AppGroup flat = groupService.create(alex.getId(), form);
		groupService.join(flat.getInviteToken(), sam.getId());
		drill = items.save(new Item(alex, "Cordless drill", null, Category.TOOL, true));
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	private ResultActions history(AppUser who, Item item, String query) throws Exception {
		return mvc.perform(get("/items/" + item.getId() + "/history" + query).with(as(who)));
	}

	private String page(String query) throws Exception {
		return history(alex, drill, query).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
	}

	// The last or first minute of a day in the server's time zone, where a wrong zone would show.
	private static Instant at(LocalDate day, int hour, int minute) {
		return day.atTime(hour, minute).atZone(ZoneId.systemDefault()).toInstant();
	}

	private Loan returned(AppUser borrower, LocalDate lent, LocalDate due, Instant back) {
		Loan loan = new Loan(drill, borrower, null, at(lent, 9, 0));
		loan.approve(due, at(lent, 10, 0));
		loan.markReturned(back);
		return loans.save(loan);
	}

	private List<String> borrowersOn(String query) throws Exception {
		return Pattern.compile("Borrower \\d+").matcher(page(query)).results().map(MatchResult::group).toList();
	}

	// Loans to "Borrower 1" (the oldest) up to "Borrower n", each to a user of their own.
	private void lendTo(int from, int to) {
		for (int i = from; i <= to; i++) {
			AppUser borrower = users.save(new AppUser("b" + i + "@example.com", "Borrower " + i, "{noop}x"));
			returned(borrower, LENT.plusDays(i), DUE.plusDays(i), at(DUE.plusDays(i), 12, 0));
		}
	}

	@Test
	void showsWhoHadItAndWhen() throws Exception {
		returned(sam, LENT, DUE, at(DUE, 23, 59));
		Loan granny = Loan.toOutsider(drill, "Granny", dates.today().plusDays(3), Instant.now());
		loans.save(granny);

		String html = page("");

		assertThat(html).contains("Cordless drill", "Sam", "2 Mar 2026 – 10 Mar 2026", "Returned on time", "Granny",
				"Not on Lendloop", "since " + dates.format(dates.today()),
				"Due " + dates.format(dates.today().plusDays(3)));
		assertThat(html.indexOf("Granny")).as("newest first").isLessThan(html.indexOf("Sam"));
	}

	@Test
	void saysHowLateItCameBack() throws Exception {
		returned(sam, LENT, DUE, at(DUE.plusDays(1), 0, 1));
		assertThat(page("")).contains("Returned 1 day late").doesNotContain("on time");
		loans.deleteAll();
		returned(sam, LENT, DUE, at(DUE.plusDays(12), 12, 0));
		assertThat(page("")).contains("Returned 12 days late");
	}

	@Test
	void isInCzechToo() throws Exception {
		returned(sam, LENT, DUE, at(DUE.plusDays(1), 12, 0));
		returned(sam, LENT, DUE, at(DUE.plusDays(3), 12, 0));
		returned(sam, LENT, DUE, at(DUE.plusDays(5), 12, 0));
		returned(sam, LENT, DUE, at(DUE, 12, 0));

		mvc.perform(get("/items/{id}/history", drill.getId()).with(as(alex)).header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("Historie půjček")))
			.andExpect(content().string(containsString("Vráceno o 1 den později")))
			.andExpect(content().string(containsString("Vráceno o 3 dny později")))
			.andExpect(content().string(containsString("Vráceno o 5 dní později")))
			.andExpect(content().string(containsString("Vráceno včas")))
			.andExpect(content().string(containsString("2. 3. 2026 – 10. 3. 2026")));
	}

	@Test
	void leavesOutRequestsAndOtherItems() throws Exception {
		Loan declined = new Loan(drill, sam, null, Instant.now());
		declined.decline(Instant.now());
		loans.save(declined);
		loans.save(new Loan(drill, sam, null, Instant.now()));
		Item tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
		loans.save(Loan.toOutsider(tent, "Granny", dates.today(), Instant.now()));

		assertThat(page("")).contains("Nobody has borrowed this yet").doesNotContain("Sam", "Granny");

		// Next to a loan too: the list and its count leave them out separately.
		loans.save(Loan.toOutsider(drill, "Uncle Bob", dates.today(), Instant.now()));
		assertThat(page("")).contains("Uncle Bob").doesNotContain("Sam", "Granny");
	}

	@Test
	void aDeletedBorrowerIsShownAsADeletedAccount() throws Exception {
		Loan loan = returned(sam, LENT, DUE, at(DUE, 12, 0));
		jdbc.update("update loan set borrower_id = null, borrower_deleted = true where id = ?", loan.getId());

		assertThat(page("")).contains("Deleted account", "2 Mar 2026 – 10 Mar 2026").doesNotContain("Sam", "null");
	}

	// Changing the id in the URL.
	@Test
	void onlyTheOwnerSeesIt() throws Exception {
		returned(sam, LENT, DUE, at(DUE, 12, 0));
		AppUser stranger = users.save(new AppUser("eve@example.com", "Eve", "{noop}x"));
		Item evesItem = items.save(new Item(stranger, "Eve's lamp", null, Category.OTHER, true));

		// Sam borrowed it and shares a group with Alex; Eve has nothing to do with either.
		history(sam, drill, "").andExpect(status().isNotFound());
		history(stranger, drill, "").andExpect(status().isNotFound());
		history(alex, evesItem, "").andExpect(status().isNotFound());
		mvc.perform(get("/items/999999/history").with(as(alex))).andExpect(status().isNotFound());
		mvc.perform(get("/items/{id}/history", drill.getId())).andExpect(redirectedUrl("/login"));
	}

	@Test
	void isSplitIntoPages() throws Exception {
		lendTo(1, 41);

		assertThat(borrowersOn("")).hasSize(20).startsWith("Borrower 41").endsWith("Borrower 22");
		assertThat(borrowersOn("?page=2")).hasSize(20).startsWith("Borrower 21").endsWith("Borrower 2");
		assertThat(borrowersOn("?page=3")).containsExactly("Borrower 1");
		assertThat(page("")).contains("Page 1 of 3", "history?page=2").doesNotContain("Newer");
		assertThat(page("?page=2")).contains("Page 2 of 3", "history?page=1", "history?page=3");
		assertThat(page("?page=3")).contains("Page 3 of 3", "history?page=2").doesNotContain("Older");
	}

	@Test
	void oddPageNumbersShowTheNearestPage() throws Exception {
		assertThat(page("?page=5")).contains("Nobody has borrowed this yet");
		lendTo(1, 21);

		for (String first : List.of("0", "-1", "-2147483648", "two", "", "1.5", "99999999999")) {
			assertThat(page("?page=" + first)).as(first).contains("Page 1 of 2");
		}
		assertThat(page("?page=2147483647")).contains("Page 2 of 2");
	}

	@Test
	void exactlyOnePageHasNoPager() throws Exception {
		lendTo(1, 20);

		assertThat(page("")).doesNotContain("Page 1 of", "class=\"pager\"");
	}

	@Test
	void aFullPageTakesAsManyQueriesAsOneLoan() throws Exception {
		Statistics statistics = entityManagers.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		List<Long> queries = new ArrayList<>();
		try {
			for (int loanCount : new int[] { 1, 20 }) {
				lendTo((int) loans.count() + 1, loanCount);
				statistics.clear();
				assertThat(borrowersOn("")).hasSize(loanCount);
				queries.add(statistics.getPrepareStatementCount());
			}
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
		assertThat(queries.get(0)).isPositive();
		assertThat(queries.get(1)).isEqualTo(queries.get(0));
	}

	@Test
	void theNameOfABorrowerIsEscaped() throws Exception {
		loans.save(Loan.toOutsider(drill, "<script>alert(1)</script>", dates.today(), Instant.now()));

		assertThat(page("")).contains("&lt;script&gt;alert(1)").doesNotContain("<script>alert(1)");
	}

	@Test
	void myThingsAndMyLoansLinkToIt() throws Exception {
		returned(sam, LENT, DUE, at(DUE, 12, 0));
		String link = "href=\"/items/" + drill.getId() + "/history\"";

		mvc.perform(get("/items").with(as(alex))).andExpect(content().string(containsString(link)));
		mvc.perform(get("/loans").with(as(alex))).andExpect(content().string(containsString(link)));
		// For Sam it is someone else's thing: no link that would only lead to "not found".
		mvc.perform(get("/loans").with(as(sam)))
			.andExpect(content().string(containsString("Cordless drill")))
			.andExpect(content().string(not(containsString(link))));
	}

	@Test
	void aLoanAppearsAsSoonAsItIsLent() throws Exception {
		mvc.perform(post("/loans/outside").with(as(alex)).with(csrf())
			.param("itemId", drill.getId().toString())
			.param("borrowerName", "Granny")
			.param("dueDate", dates.today().toString()));

		assertThat(page("")).contains("Granny", "since " + dates.format(dates.today()));
	}
}
