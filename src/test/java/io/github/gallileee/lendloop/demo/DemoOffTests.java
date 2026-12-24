package io.github.gallileee.lendloop.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestBuilders.formLogin;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

// The app without a profile, on a database of its own: the one WebTest shares is emptied after every
// test, so it would look clean even if something had been put there at startup.
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:demo-off;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
		+ "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1")
@AutoConfigureMockMvc
class DemoOffTests {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Test
	void aNormalStartCreatesNoUsersAndOffersNoDemoLogin() throws Exception {
		assertThat(jdbc.queryForObject("select count(*) from app_user", Long.class)).isZero();
		mvc.perform(get("/login"))
			.andExpect(content().string(not(containsString(DemoData.PASSWORD))))
			.andExpect(content().string(not(containsString("demo"))));
		for (DemoData.Person person : DemoData.PEOPLE) {
			mvc.perform(formLogin().userParameter("email").user(person.email()).password(DemoData.PASSWORD))
				.andExpect(unauthenticated());
		}
	}
}
