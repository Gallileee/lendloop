package io.github.gallileee.lendloop.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import com.sun.net.httpserver.HttpServer;
import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailSendException;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

// The whole app with MAIL_TRANSPORT=http against a local fake of Resend's API: emails go there (even
// with an SMTP server configured), and a refusal takes the same path as an SMTP failure.
class HttpMailTransportTests extends WebTest {

	private static final String KEY = "re_test_wiring";
	private static final BlockingQueue<Request> REQUESTS = new LinkedBlockingQueue<>();
	private static final AtomicInteger STATUS = new AtomicInteger(200);
	private static final HttpServer FAKE_RESEND = start();

	record Request(String authorization, String body) {
	}

	@DynamicPropertySource
	static void http(DynamicPropertyRegistry properties) {
		properties.add("lendloop.mail.transport", () -> "http");
		properties.add("lendloop.mail.resend.api-key", () -> KEY);
		properties.add("lendloop.mail.resend.base-url", () -> "http://127.0.0.1:" + FAKE_RESEND.getAddress().getPort());
		// An SMTP server nobody listens on: if an email went there, the fake would never see it.
		properties.add("spring.mail.host", () -> "127.0.0.1");
		properties.add("spring.mail.port", () -> "1");
	}

	@Autowired
	Mailer mailer;

	@Autowired
	AppUserRepository users;

	private static HttpServer start() {
		try {
			HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
			server.createContext("/emails", exchange -> {
				REQUESTS.add(new Request(exchange.getRequestHeaders().getFirst("Authorization"),
						new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
				byte[] answer = (STATUS.get() == 200 ? "{\"id\":\"1\"}"
						: "{\"statusCode\":" + STATUS.get() + ",\"name\":\"validation_error\",\"message\":\"nope\"}")
					.getBytes(StandardCharsets.UTF_8);
				exchange.getResponseHeaders().add("Content-Type", "application/json");
				exchange.sendResponseHeaders(STATUS.get(), answer.length);
				exchange.getResponseBody().write(answer);
				exchange.close();
			});
			server.start();
			return server;
		}
		catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	@AfterAll
	static void stop() {
		FAKE_RESEND.stop(0);
	}

	@BeforeEach
	void reset() {
		REQUESTS.clear();
		STATUS.set(200);
	}

	@Test
	void theSignUpConfirmationGoesThroughTheApi() throws Exception {
		mvc.perform(register("kim@example.com")).andExpect(redirectedUrl("/login"));

		Request request = REQUESTS.poll(5, TimeUnit.SECONDS);
		assertThat(request).isNotNull();
		assertThat(request.authorization()).isEqualTo("Bearer " + KEY);
		assertThat(request.body()).contains("\"from\":\"Lendloop <no-reply@lendloop.test>\"")
			.contains("\"to\":[\"kim@example.com\"]")
			.contains("\"subject\":\"Confirm your email for Lendloop\"")
			.contains("/verify-email?token=")
			.doesNotContain("List-Unsubscribe");
		assertThat(REQUESTS).isEmpty();
	}

	@Test
	void aNotificationKeepsItsOneClickUnsubscribeHeaders() throws Exception {
		mailer.send("sam@example.com", "“Catan” is due back tomorrow", "Hi Sam", "https://lendloop.test/u?s=1");

		Request request = REQUESTS.poll(5, TimeUnit.SECONDS);
		assertThat(request).isNotNull();
		assertThat(request.body()).contains(
				"\"headers\":{\"List-Unsubscribe\":\"<https://lendloop.test/u?s=1>\","
						+ "\"List-Unsubscribe-Post\":\"List-Unsubscribe=One-Click\"}");
	}

	// Like an SMTP server that is down: the account exists, the failure is only logged.
	@Test
	void aRefusedEmailDoesNotStopTheSignUp() throws Exception {
		STATUS.set(422);

		mvc.perform(register("lee@example.com")).andExpect(redirectedUrl("/login"));

		assertThat(REQUESTS.poll(5, TimeUnit.SECONDS)).isNotNull();
		assertThat(users.findByEmail("lee@example.com")).isPresent();
		assertThatExceptionOfType(MailSendException.class)
			.isThrownBy(() -> mailer.send("lee@example.com", "Hi", "Text", null))
			.withMessageContaining("HTTP 422");
	}

	private static MockHttpServletRequestBuilder register(String email) {
		return post("/register").with(csrf())
			.param("email", email)
			.param("displayName", "Kim")
			.param("password", "correct horse battery")
			.param("confirmPassword", "correct horse battery");
	}
}
