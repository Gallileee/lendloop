package io.github.gallileee.lendloop.item;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.book.Isbn;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import jakarta.persistence.EntityManagerFactory;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.IntStream;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// Search, filters and pages on My things.
class MyThingsSearchTests extends WebTest {

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	ItemService itemService;

	@Autowired
	LoanService loans;

	@Autowired
	EntityManagerFactory entityManagers;

	AppUser alex;
	AppUser sam;

	@BeforeEach
	void createUsers() {
		alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}x"));
		sam = users.save(new AppUser("sam@example.com", "Sam", "{noop}x"));
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	private Item item(AppUser owner, String name, String description, Category category, boolean available) {
		return items.save(new Item(owner, name, description, category, available));
	}

	private void lend(Item item) {
		loans.lendToOutsider(item.getId(), alex.getId(), "Grandma", LocalDate.now().plusDays(3));
	}

	private List<String> found(String q, String category, String state) {
		return itemService.search(alex.getId(), MyThingsFilter.parse(q, category, state), 1)
			.items().stream().map(Item::getName).toList();
	}

	@Test
	void textFindsTheNameDescriptionAndIsbnOfMyThingsOnly() {
		Item dune = item(alex, "Dune", "Frank Herbert", Category.BOOK, true);
		dune.setIsbn(new Isbn("9780441013593"));
		items.save(dune);
		item(alex, "Vrtačka", "Bosch, 100%", Category.TOOL, true);
		item(sam, "Dune II", null, Category.BOOK, true);

		assertThat(found("dune", null, null)).containsExactly("Dune");
		assertThat(found("HERBERT", null, null)).containsExactly("Dune");
		assertThat(found("978-0-441-01359-3", null, null)).containsExactly("Dune");
		assertThat(found("vrtacky", null, null)).containsExactly("Vrtačka");
		assertThat(found("%", null, null)).containsExactly("Vrtačka");
		assertThat(found("_", null, null)).isEmpty();
		// PostgreSQL refuses text with a zero character.
		assertThat(found("du\0ne", null, null)).isEmpty();
		assertThat(found("\0dune\0", null, null)).containsExactly("Dune");
		assertThat(found("' or 1=1 --", null, null)).isEmpty();
	}

	@Test
	void categoryAndStateNarrowTheListTogether() {
		item(alex, "Free game", null, Category.GAME, true);
		lend(item(alex, "Lent game", null, Category.GAME, true));
		lend(item(alex, "Lent private tool", null, Category.TOOL, false));
		item(alex, "Private tool", null, Category.TOOL, false);

		assertThat(found(null, null, "FREE")).containsExactly("Free game");
		assertThat(found(null, null, "LENT")).containsExactly("Lent game", "Lent private tool");
		assertThat(found(null, null, "NOT_LENDING")).containsExactly("Lent private tool", "Private tool");
		assertThat(found("private", "TOOL", "LENT")).containsExactly("Lent private tool");
		assertThat(found(null, "BOOK", "LENT")).isEmpty();
		// A returned loan doesn't count.
		loans.markReturned(loans.overview(alex.getId()).lentOut().get(0).getId(), alex.getId());
		assertThat(found(null, null, "LENT")).hasSize(1);
	}

	@Test
	void thePageShowsWhatWasSearchedForAndIgnoresNonsense() throws Exception {
		item(alex, "Catan", null, Category.GAME, true);
		item(alex, "Tent", null, Category.OUTDOOR, true);

		mvc.perform(get("/items").with(as(alex)).param("q", "\"><script>alert(1)</script>"))
			.andExpect(content().string(containsString("Nothing matches your search.")))
			.andExpect(content().string(not(containsString("<script>alert(1)"))))
			.andExpect(content().string(not(containsString("Nothing here yet"))));
		mvc.perform(get("/items").with(as(alex)).param("q", "cat").param("category", "GAME").param("state", "FREE"))
			.andExpect(content().string(containsString("1 of 2 things")))
			.andExpect(content().string(containsString("value=\"cat\"")))
			.andExpect(content().string(containsString("<option value=\"GAME\" selected=\"selected\">")))
			.andExpect(content().string(containsString("<option value=\"FREE\" selected=\"selected\">")));
		mvc.perform(get("/items").with(as(alex)).param("category", "SPACESHIP").param("state", "x").param("page", "x"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Tent")));
		mvc.perform(get("/items").with(as(alex)).param("state", "LENT").header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("Hledání nic nenašlo.")));
	}

	@Test
	void longListsComeInPagesThatKeepTheSearch() throws Exception {
		for (int i = 1; i <= 45; i++) {
			// Mixed case, and the same name more than once: the order must still be stable.
			item(alex, (i % 2 == 0 ? "game " : "Game ") + i / 10, null, Category.GAME, true);
		}
		item(alex, "Tent", null, Category.OUTDOOR, true);

		MyThingsFilter games = MyThingsFilter.parse("game", null, null);
		List<Long> all = IntStream.rangeClosed(1, 3)
			.mapToObj(page -> itemService.search(alex.getId(), games, page).items())
			.flatMap(List::stream).map(Item::getId).toList();
		assertThat(all).hasSize(45).doesNotHaveDuplicates();
		assertThat(itemService.search(alex.getId(), games, 99).page()).isEqualTo(3);
		assertThat(itemService.search(alex.getId(), games, -1).page()).isEqualTo(1);

		mvc.perform(get("/items").with(as(alex)).param("q", "game").param("category", "GAME").param("page", "2"))
			.andExpect(content().string(containsString("href=\"/items?q=game&amp;category=GAME&amp;state=&amp;page=1\"")))
			.andExpect(content().string(containsString("href=\"/items?q=game&amp;category=GAME&amp;state=&amp;page=3\"")))
			.andExpect(content().string(containsString("Page 2 of 3")));
	}

	@Test
	void moreThingsDontMeanMoreQueries() throws Exception {
		lend(item(alex, "Lent 0", null, Category.GAME, true));
		long few = queriesOfThePage();
		for (int i = 1; i < 15; i++) {
			lend(item(alex, "Lent " + i, null, Category.GAME, true));
		}
		assertThat(queriesOfThePage()).isEqualTo(few);
	}

	private long queriesOfThePage() throws Exception {
		Statistics statistics = entityManagers.unwrap(SessionFactory.class).getStatistics();
		statistics.setStatisticsEnabled(true);
		try {
			statistics.clear();
			mvc.perform(get("/items").with(as(alex)).param("state", "LENT")).andExpect(status().isOk());
			return statistics.getPrepareStatementCount();
		}
		finally {
			statistics.setStatisticsEnabled(false);
		}
	}
}
