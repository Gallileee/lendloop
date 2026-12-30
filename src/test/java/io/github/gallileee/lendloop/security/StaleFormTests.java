package io.github.gallileee.lendloop.security;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;

// Forms sent with a token that isn't valid any more.
class StaleFormTests extends WebTest {

	private static final String PASSWORD = "correct horse battery";

	@Autowired
	AppUserRepository users;

	@Autowired
	PasswordEncoder passwordEncoder;

	@BeforeEach
	void createUser() {
		users.save(new AppUser("kim@example.com", "Kim", passwordEncoder.encode(PASSWORD)));
	}

	private MockHttpSession login() throws Exception {
		MockHttpSession session = new MockHttpSession();
		mvc.perform(post("/login").session(session).with(csrf()).param("email", "kim@example.com").param("password", PASSWORD))
			.andExpect(redirectedUrl("/items"));
		return session;
	}

	@Test
	void pressingLogInTwiceIsBeingLoggedIn() throws Exception {
		MockHttpSession session = login();
		for (String form : new String[] { "/login", "/register" }) {
			mvc.perform(post(form).session(session).param("email", "kim@example.com").param("password", PASSWORD))
				.andExpect(redirectedUrl("/items"));
		}
		mvc.perform(get("/items").session(session)).andExpect(status().isOk());
	}

	@Test
	void afterARestartTheFormSaysThatNothingWasSent() throws Exception {
		for (String form : new String[] { "/login", "/register", "/forgot-password" }) {
			mvc.perform(post(form).param("email", "kim@example.com")).andExpect(redirectedUrl(form + "?expired"));
			mvc.perform(get(form).param("expired", "")).andExpect(content().string(containsString("nothing was sent")));
		}
		mvc.perform(post("/groups").param("name", "Flat")).andExpect(redirectedUrl("/login?expired"));
	}

	@Test
	void someoneLoggedInIsStillRefused() throws Exception {
		mvc.perform(post("/groups").session(login()).param("name", "Flat")).andExpect(status().isForbidden());
	}
}
