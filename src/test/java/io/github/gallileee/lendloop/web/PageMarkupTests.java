package io.github.gallileee.lendloop.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.mail.Mailer;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

// Things the browser check of 2026-12-11 found in the pages themselves: a duplicate id on
// Settings, a missing icon (a 404 in the console on every page) and uneven card edges.
class PageMarkupTests extends WebTest {

	private static final String PASSWORD = "alex password 12345";
	private static final Pattern ID = Pattern.compile("\\sid=\"([^\"]+)\"");

	@MockitoBean
	Mailer mailer;

	@Autowired
	AppUserRepository users;

	@Autowired
	PasswordEncoder passwordEncoder;

	MockHttpSession session;

	@BeforeEach
	void logIn() throws Exception {
		users.save(new AppUser("alex@example.com", "Alex", passwordEncoder.encode(PASSWORD)));
		session = (MockHttpSession) mvc
			.perform(post("/login").with(csrf()).param("email", "alex@example.com").param("password", PASSWORD))
			.andExpect(authenticated())
			.andReturn()
			.getRequest()
			.getSession(false);
	}

	private String settingsPage() throws Exception {
		return mvc.perform(get("/settings").session(session))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();
	}

	private static List<String> duplicateIds(String html) {
		Map<String, Long> counts = ID.matcher(html)
			.results()
			.map(m -> m.group(1))
			.collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));
		return counts.entrySet().stream().filter(e -> e.getValue() > 1).map(Map.Entry::getKey).sorted().toList();
	}

	@Test
	void settingsHasNoDuplicateIds() throws Exception {
		String html = settingsPage();

		assertThat(duplicateIds(html)).isEmpty();
		// Both password fields are still there, each with its own id.
		assertThat(html).contains("id=\"email-current-password\"", "id=\"currentPassword\"");
	}

	@Test
	void settingsHasNoDuplicateIdsWhileAnEmailChangeWaits() throws Exception {
		mvc.perform(post("/settings/email").session(session)
			.with(csrf())
			.param("newEmail", "alex.new@example.com")
			.param("currentPassword", PASSWORD));

		String html = settingsPage();

		assertThat(html).contains("alex.new@example.com");
		assertThat(duplicateIds(html)).isEmpty();
	}

	@Test
	void settingsHasNoDuplicateIdsWhenTheEmailFormComesBackWithAnError() throws Exception {
		String html = mvc
			.perform(post("/settings/email").session(session)
				.with(csrf())
				.param("newEmail", "alex.new@example.com")
				.param("currentPassword", "not the password"))
			.andExpect(status().isOk())
			.andReturn()
			.getResponse()
			.getContentAsString();

		assertThat(html).contains("field-error");
		assertThat(duplicateIds(html)).isEmpty();
	}

	@Test
	void theIconLoadsWithoutALogin() throws Exception {
		mvc.perform(get("/favicon.svg"))
			.andExpect(status().isOk())
			.andExpect(content().contentTypeCompatibleWith("image/svg+xml"))
			.andExpect(content().string(containsString("<svg")));
	}

	@Test
	void pagesLinkTheIcon() throws Exception {
		mvc.perform(get("/login"))
			.andExpect(content().string(containsString("<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\">")));
		assertThat(settingsPage()).contains("<link rel=\"icon\" type=\"image/svg+xml\" href=\"/favicon.svg\">");
	}

	@Test
	void cardsHaveNoExtraSpaceAtTheirEdges() throws Exception {
		mvc.perform(get("/css/app.css"))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString(".card > :first-child { margin-top: 0; }")))
			.andExpect(content().string(containsString(".card > :last-child { margin-bottom: 0; }")))
			// An item card with nothing to do (your own, in a group) has no empty row at the bottom.
			.andExpect(content().string(containsString(".item-actions:not(:has(*)) { display: none; }")));
	}
}
