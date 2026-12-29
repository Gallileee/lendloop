package io.github.gallileee.lendloop.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.loan.LoanStatus;
import io.github.gallileee.lendloop.web.Dates;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("demo")
class DemoDataTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	Environment environment;

	@Autowired
	Dates dates;

	@Test
	void theDatabaseIsInMemory() {
		assertThat(environment.getProperty("spring.datasource.url")).startsWith("jdbc:h2:mem:lendloop-demo;");
	}

	@Test
	void thereIsALoanInEveryStatusAndTheDatesFollowToday() {
		assertThat(jdbc.queryForList("select distinct status from loan", String.class))
			.containsExactlyInAnyOrderElementsOf(Arrays.stream(LoanStatus.values()).map(Enum::name).toList());
		assertThat(count("status = 'ACTIVE' and due_date < ?", dates.today())).as("overdue").isEqualTo(1);
		assertThat(count("status = 'ACTIVE' and due_date = ?", dates.today().plusDays(1))).as("due tomorrow").isEqualTo(1);
		assertThat(count("status = 'ACTIVE' and borrower_name is not null")).as("outside the app").isEqualTo(1);
	}

	@Test
	void someoneAskedForMoreTimeAndSomeoneIsWaitingForAThingThatIsOut() {
		assertThat(count("extension_status = 'OPEN' and extension_due_date > due_date")).isEqualTo(1);
		assertThat(count("status = 'RETURNED' and original_due_date < due_date")).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from waiting", Long.class)).isEqualTo(4);
		assertThat(jdbc.queryForObject("""
				select count(*) from waiting w join loan l on l.item_id = w.item_id and l.status = 'ACTIVE'
				join item i on i.id = w.item_id where l.borrower_id <> w.user_id and i.owner_id <> w.user_id""",
				Long.class)).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from waiting where turn_until > current_timestamp and told_at is not null",
				Long.class)).as("someone's turn").isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from waiting where from_request", Long.class)).isEqualTo(1);
	}

	@Test
	void someoneIsLookingForAThingNobodyHasListed() {
		assertThat(jdbc.queryForList("select title from wanted_item where needed_until > ?", String.class, dates.today()))
			.singleElement().satisfies(title -> assertThat(jdbc.queryForObject(
					"select count(*) from item where name = ?", Long.class, title)).isZero());
	}

	@Test
	void theHistoryIsInOrderAndNotInTheFuture() {
		assertThat(count("requested_at > current_timestamp or decided_at > current_timestamp "
				+ "or returned_at > current_timestamp"))
			.isZero();
		assertThat(count("decided_at < requested_at or returned_at < decided_at")).isZero();
		assertThat(count("borrower_id = (select owner_id from item where item.id = item_id)")).as("own things").isZero();
	}

	@Test
	void theLoginPageShowsEveryDemoLogin() throws Exception {
		var page = mvc.perform(get("/login")).andExpect(status().isOk())
			.andExpect(content().string(containsString(DemoData.PASSWORD)));
		for (DemoData.Person person : DemoData.PEOPLE) {
			page.andExpect(content().string(containsString("Log in as " + person.name())))
				.andExpect(content().string(containsString(person.email())));
		}
		mvc.perform(get("/login").header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("Přihlásit se jako " + DemoData.PEOPLE.get(0).name())));
	}

	@Test
	void everyDemoLoginWorksAndEveryPageHasSomethingOnIt() throws Exception {
		Long groupId = jdbc.queryForObject("select id from app_group", Long.class);
		for (DemoData.Person person : DemoData.PEOPLE) {
			MockHttpSession session = (MockHttpSession) mvc
				.perform(formLogin().userParameter("email").user(person.email()).password(DemoData.PASSWORD))
				.andExpect(authenticated())
				.andReturn().getRequest().getSession();
			String ownThing = jdbc.queryForObject("select min(i.name) from item i join app_user u on u.id = i.owner_id "
					+ "where u.email = ?", String.class, person.email());
			mvc.perform(get("/items").session(session)).andExpect(content().string(containsString(ownThing)));
			mvc.perform(get("/groups/" + groupId).session(session)).andExpect(status().isOk());
			mvc.perform(get("/loans").session(session)).andExpect(status().isOk());
			mvc.perform(get("/settings").session(session)).andExpect(status().isOk());
		}
	}

	private Long count(String where, Object... args) {
		return jdbc.queryForObject("select count(*) from loan where " + where, Long.class, args);
	}
}
