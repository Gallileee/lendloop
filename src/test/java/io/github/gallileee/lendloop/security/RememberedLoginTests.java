package io.github.gallileee.lendloop.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import jakarta.servlet.http.Cookie;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// "Keep me logged in on this device", and forms that survive a restart of the server. The CSRF tokens are
// the ones in the pages, not csrf() from spring-security-test, since where they are kept is part of this.
// csrf() also leaves a session-based token store behind in the application context it was used in, so this
// class has a context of its own, with the cookies as in production.
@TestPropertySource(properties = "server.servlet.session.cookie.secure=true")
class RememberedLoginTests extends WebTest {

	private static final String PASSWORD = "kims password 12345";
	private static final String NEW_PASSWORD = "kims new password 678";
	private static final String REMEMBER = "__Host-lendloop-login";
	private static final Pattern CSRF = Pattern.compile("name=\"_csrf\" value=\"([^\"]+)\"");

	@Autowired
	AppUserRepository users;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	PasswordResetService passwordResets;

	AppUser kim;

	@BeforeEach
	void createUsers() {
		kim = users.save(new AppUser("kim@example.com", "Kim", passwordEncoder.encode(PASSWORD)));
		users.save(new AppUser("ben@example.com", "Ben", passwordEncoder.encode(PASSWORD)));
	}

	// Keeps cookies and the session like a browser.
	private class Browser {

		final Map<String, Cookie> cookies = new LinkedHashMap<>();
		MockHttpSession session;

		MockHttpServletResponse open(String path) throws Exception {
			return send(get(path));
		}

		// The CSRF token of a page that was opened; each page is a tab with its own.
		String tokenOn(String path) throws Exception {
			Matcher token = CSRF.matcher(open(path).getContentAsString());
			assertThat(token.find()).as("a form on " + path).isTrue();
			return token.group(1);
		}

		String submit(String path, String token, String... fields) throws Exception {
			MockHttpServletRequestBuilder request = post(path);
			if (token != null) {
				request.param("_csrf", token);
			}
			for (int i = 0; i < fields.length; i += 2) {
				request.param(fields[i], fields[i + 1]);
			}
			return send(request).getRedirectedUrl();
		}

		Browser logIn(String email, String password, boolean remember) throws Exception {
			String token = tokenOn("/login");
			String to = remember ? submit("/login", token, "email", email, "password", password, "remember", "on")
					: submit("/login", token, "email", email, "password", password);
			assertThat(to).isEqualTo("/items");
			return this;
		}

		// Sessions are in the server's memory.
		void serverRestarts() {
			session = null;
		}

		// Cookies without an age go; the server keeps running, but the session's cookie is one of them.
		void browserRestarts() {
			session = null;
			cookies.values().removeIf(cookie -> cookie.getMaxAge() < 0);
		}

		boolean isLoggedIn() throws Exception {
			return open("/items").getStatus() == 200;
		}

		String key() {
			return cookies.containsKey(REMEMBER) ? cookies.get(REMEMBER).getValue() : null;
		}

		private MockHttpServletResponse send(MockHttpServletRequestBuilder request) throws Exception {
			if (session != null && !session.isInvalid()) {
				request.session(session);
			}
			if (!cookies.isEmpty()) {
				request.cookie(cookies.values().toArray(Cookie[]::new));
			}
			MvcResult result = mvc.perform(request).andReturn();
			session = (MockHttpSession) result.getRequest().getSession(false);
			for (Cookie cookie : result.getResponse().getCookies()) {
				if (cookie.getMaxAge() == 0) {
					cookies.remove(cookie.getName());
				}
				else {
					cookies.put(cookie.getName(), cookie);
				}
			}
			return result.getResponse();
		}
	}

	private Browser remembered() throws Exception {
		return new Browser().logIn("kim@example.com", PASSWORD, true);
	}

	// Someone who copied the cookie earlier.
	private Browser withKey(String key) {
		Browser thief = new Browser();
		thief.cookies.put(REMEMBER, new Cookie(REMEMBER, key));
		return thief;
	}

	private int rows() {
		return jdbc.queryForObject("select count(*) from remembered_login", Integer.class);
	}

	@Test
	void aRestartLogsOutOnlyWhoDidNotAskToBeRemembered() throws Exception {
		Browser laptop = remembered();
		Browser library = new Browser().logIn("kim@example.com", PASSWORD, false);
		assertThat(library.key()).isNull();

		laptop.serverRestarts();
		library.serverRestarts();

		assertThat(laptop.isLoggedIn()).isTrue();
		assertThat(library.isLoggedIn()).isFalse();
	}

	@Test
	void theLoginPageOffersItUnticked() throws Exception {
		assertThat(new Browser().open("/login").getContentAsString())
			.containsPattern("<input type=\"checkbox\" name=\"remember\"[^>]*>")
			.doesNotContainPattern("name=\"remember\"[^>]*checked")
			.contains("Keep me logged in on this device");
	}

	@Test
	void theCookieIsOutOfReachAndTheDatabaseHasOnlyItsHash() throws Exception {
		Browser laptop = remembered();
		Cookie cookie = laptop.cookies.get(REMEMBER);
		for (Cookie each : new Cookie[] { cookie, laptop.open("/items").getCookie("__Host-lendloop-csrf") }) {
			assertThat(each.isHttpOnly()).isTrue();
			assertThat(each.getSecure()).isTrue();
			assertThat(each.getAttribute("SameSite")).isEqualTo("Lax");
			assertThat(each.getPath()).isEqualTo("/");
			assertThat(each.getDomain()).isNull();
		}
		assertThat(Duration.ofSeconds(cookie.getMaxAge())).isBetween(Duration.ofDays(30).minusMinutes(1),
				Duration.ofDays(30));
		assertThat(jdbc.queryForObject("select token_hash from remembered_login", String.class))
			.isEqualTo(OneTimeTokens.hash(laptop.key()));
	}

	@Test
	void formsOpenedBeforeTheRestartAreStillSent() throws Exception {
		Browser laptop = remembered();
		String firstTab = laptop.tokenOn("/groups");
		String secondTab = laptop.tokenOn("/groups");
		laptop.serverRestarts();

		assertThat(laptop.submit("/groups", firstTab, "name", "Flat 4B")).startsWith("/groups/");
		assertThat(laptop.submit("/groups", secondTab, "name", "Climbing")).startsWith("/groups/");
		assertThat(jdbc.queryForObject("select count(*) from app_group", Integer.class)).isEqualTo(2);
	}

	@Test
	void tabsRestoredByTheBrowserCanStillSendTheirForms() throws Exception {
		Browser laptop = remembered();
		String restoredTab = laptop.tokenOn("/groups");
		laptop.browserRestarts();
		assertThat(laptop.isLoggedIn()).isTrue();
		assertThat(laptop.submit("/groups", restoredTab, "name", "Flat 4B")).startsWith("/groups/");

		laptop.submit("/logout", laptop.tokenOn("/items"));
		assertThat(laptop.cookies).as("nothing is left after logging out").isEmpty();
	}

	@Test
	void theLoginFormSurvivesARestartToo() throws Exception {
		Browser laptop = new Browser();
		String token = laptop.tokenOn("/login");
		laptop.serverRestarts();
		assertThat(laptop.submit("/login", token, "email", "kim@example.com", "password", PASSWORD)).isEqualTo("/items");
	}

	@Test
	void aRememberedPersonsFormNeedsItsToken() throws Exception {
		Browser laptop = remembered();
		laptop.serverRestarts();
		assertThat(laptop.submit("/groups", null, "name", "Flat 4B")).isEqualTo("/login?expired");
		assertThat(laptop.submit("/groups", "made-up", "name", "Flat 4B")).isEqualTo("/login?expired");
		assertThat(jdbc.queryForObject("select count(*) from app_group", Integer.class)).isZero();

		// They are logged in again by then, so they aren't asked to log in.
		assertThat(laptop.open("/login?expired=").getRedirectedUrl()).isEqualTo("/items?expired");
		assertThat(laptop.open("/items?expired=").getContentAsString()).contains("nothing was sent");
	}

	@Test
	void loggingOutForgetsTheDevice() throws Exception {
		Browser laptop = remembered();
		String key = laptop.key();
		assertThat(laptop.submit("/logout", laptop.tokenOn("/items"))).isEqualTo("/login?logout");

		assertThat(laptop.key()).isNull();
		assertThat(laptop.isLoggedIn()).isFalse();
		assertThat(withKey(key).isLoggedIn()).isFalse();
		assertThat(rows()).isZero();
	}

	@Test
	void loggingOutWorksWithAStaleToken() throws Exception {
		Browser laptop = remembered();
		String key = laptop.key();
		laptop.serverRestarts();
		assertThat(laptop.submit("/logout", "stale")).isEqualTo("/login?logout");
		assertThat(laptop.isLoggedIn()).isFalse();
		assertThat(withKey(key).isLoggedIn()).isFalse();
	}

	@Test
	void loggingOutWorksInATabFromBeforeTheLastLogin() throws Exception {
		Browser laptop = remembered();
		String oldTab = laptop.tokenOn("/items");
		laptop.submit("/logout", laptop.tokenOn("/items"));
		laptop.logIn("kim@example.com", PASSWORD, true);

		assertThat(laptop.submit("/logout", oldTab)).isEqualTo("/login?logout");
		assertThat(laptop.key()).isNull();
		assertThat(laptop.isLoggedIn()).isFalse();
	}

	@Test
	void loggingInAgainIsRememberedToo() throws Exception {
		Browser laptop = remembered();
		String firstKey = laptop.key();
		laptop.logIn("kim@example.com", PASSWORD, true);
		laptop.serverRestarts();
		assertThat(laptop.isLoggedIn()).isTrue();
		assertThat(withKey(firstKey).isLoggedIn()).isFalse();
		assertThat(rows()).isEqualTo(1);
	}

	// A new key has the account's newest session version, so only what ends sessions may give one. Otherwise
	// saving a name on a lost phone could undo a "log out everywhere else" that happened at the same moment.
	@Test
	void aNewNameGivesNoNewKey() throws Exception {
		Browser laptop = remembered();
		String key = laptop.key();
		assertThat(laptop.submit("/settings", laptop.tokenOn("/settings"), "displayName", "Kimberly"))
			.isEqualTo("/settings");
		assertThat(laptop.key()).isEqualTo(key);
	}

	@Test
	void itEndsAfterThirtyDays() throws Exception {
		Browser laptop = remembered();
		jdbc.update("update remembered_login set expires_at = ?", Timestamp.from(Instant.now().minusSeconds(1)));
		laptop.serverRestarts();
		assertThat(laptop.isLoggedIn()).isFalse();
		assertThat(laptop.key()).as("a cookie that no longer works is removed").isNull();

		// Expired rows go when someone else is remembered.
		new Browser().logIn("ben@example.com", PASSWORD, true);
		assertThat(rows()).isEqualTo(1);
	}

	@Test
	void logOutEverywhereElseForgetsTheOtherDevices() throws Exception {
		Browser laptop = remembered();
		Browser phone = remembered();
		String oldKey = laptop.key();
		Instant inAWeek = Instant.now().plus(Duration.ofDays(7));
		jdbc.update("update remembered_login set expires_at = ?", Timestamp.from(inAWeek));

		laptop.submit("/settings/sessions", laptop.tokenOn("/settings"));
		assertThat(Duration.ofSeconds(laptop.cookies.get(REMEMBER).getMaxAge())).as("no longer than before")
			.isLessThanOrEqualTo(Duration.ofDays(7));
		assertThat(rows()).as("the phone's and the laptop's new one, the old one is gone").isEqualTo(2);
		laptop.serverRestarts();
		phone.serverRestarts();

		assertThat(laptop.isLoggedIn()).isTrue();
		assertThat(phone.isLoggedIn()).isFalse();
		assertThat(withKey(oldKey).isLoggedIn()).isFalse();
	}

	@Test
	void aPasswordChangeForgetsTheOtherDevices() throws Exception {
		Browser laptop = remembered();
		Browser phone = remembered();
		String oldKey = laptop.key();

		assertThat(laptop.submit("/settings/password", laptop.tokenOn("/settings"), "currentPassword", PASSWORD,
				"newPassword", NEW_PASSWORD, "confirmPassword", NEW_PASSWORD)).isEqualTo("/settings");
		laptop.serverRestarts();
		phone.serverRestarts();

		assertThat(laptop.isLoggedIn()).isTrue();
		assertThat(phone.isLoggedIn()).isFalse();
		assertThat(withKey(oldKey).isLoggedIn()).isFalse();
	}

	@Test
	void aChangeInABrowserThatIsNotRememberedDoesNotRememberIt() throws Exception {
		Browser library = new Browser().logIn("kim@example.com", PASSWORD, false);
		library.submit("/settings/sessions", library.tokenOn("/settings"));
		assertThat(library.key()).isNull();
		assertThat(library.isLoggedIn()).isTrue();
	}

	@Test
	void aPasswordResetForgetsEveryDevice() throws Exception {
		Browser phone = remembered();
		String token = "t".repeat(43);
		jdbc.update("insert into password_reset_token (user_id, token_hash, expires_at, created_at) values (?, ?, ?, ?)",
				kim.getId(), OneTimeTokens.hash(token), Timestamp.from(Instant.now().plusSeconds(600)),
				Timestamp.from(Instant.now()));
		assertThat(passwordResets.resetPassword(token, NEW_PASSWORD)).isPresent();

		// The open session ends first, and the cookie doesn't bring it back.
		assertThat(phone.open("/items").getRedirectedUrl()).isEqualTo("/login?ended");
		assertThat(phone.isLoggedIn()).isFalse();
	}

	@Test
	void someoneElseLoggingInHereReplacesThePerson() throws Exception {
		Browser shared = remembered();
		String kimsKey = shared.key();
		shared.logIn("ben@example.com", PASSWORD, false);
		shared.serverRestarts();
		assertThat(shared.isLoggedIn()).as("the browser doesn't turn back into Kim's").isFalse();
		assertThat(withKey(kimsKey).isLoggedIn()).isFalse();
	}

	@Test
	void deletingTheAccountForgetsTheDevice() throws Exception {
		Browser laptop = remembered();
		assertThat(laptop.submit("/settings/delete", laptop.tokenOn("/settings"), "currentPassword", PASSWORD))
			.isEqualTo("/login?deleted");
		assertThat(laptop.key()).isNull();
		assertThat(rows()).isZero();
	}

	@Test
	void madeUpKeysAreRemovedAndOpenNothing() throws Exception {
		for (String key : new String[] { "x", "A".repeat(43), "' or 1=1 --" }) {
			Browser stranger = withKey(key);
			assertThat(stranger.isLoggedIn()).isFalse();
			assertThat(stranger.key()).isNull();
		}
	}
}
