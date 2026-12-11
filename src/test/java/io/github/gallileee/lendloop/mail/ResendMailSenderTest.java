package io.github.gallileee.lendloop.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSendException;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

// The request Resend gets (https://resend.com/docs/api-reference/emails/send-email), and what a
// failure turns into. Never talks to Resend: a MockRestServiceServer for the exact request, a local
// com.sun.net.httpserver for the real HTTP client.
class ResendMailSenderTest {

	private static final String BASE = "https://resend.test";
	private static final String KEY = "re_test_0123456789";
	private static final String FROM = "Lendloop <no-reply@lendloop.example>";
	private static final String UNSUBSCRIBE = "https://lendloop.example/unsubscribe?u=7&l=BORROWED&s=abc";

	MockRestServiceServer server;
	ResendMailSender sender;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		server = MockRestServiceServer.bindTo(builder).build();
		sender = new ResendMailSender(builder, BASE, KEY);
	}

	@Test
	void aNotificationIsOneJsonPostWithTheUnsubscribeHeaders() {
		server.expect(requestTo(BASE + "/emails"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header("Authorization", "Bearer " + KEY))
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("""
					{"from": "Lendloop <no-reply@lendloop.example>",
					 "to": ["sam@example.com"],
					 "subject": "“Catan” is due back tomorrow",
					 "text": "Hi Sam,\\n\\nplease bring it back.\\n",
					 "headers": {
					   "List-Unsubscribe": "<https://lendloop.example/unsubscribe?u=7&l=BORROWED&s=abc>",
					   "List-Unsubscribe-Post": "List-Unsubscribe=One-Click"}}""", JsonCompareMode.STRICT))
			.andRespond(withSuccess("{\"id\": \"49a3999c-0ce1-4ea6-ab68-afcd6dc2e794\"}", MediaType.APPLICATION_JSON));

		sender.send(FROM, "sam@example.com", "“Catan” is due back tomorrow", "Hi Sam,\n\nplease bring it back.\n",
				UNSUBSCRIBE);

		server.verify();
	}

	// A password reset or a sign-up confirmation must not be unsubscribable.
	@Test
	void anEmailSomeoneAskedForHasNoHeaders() {
		server.expect(requestTo(BASE + "/emails"))
			.andExpect(content().json("""
					{"from": "Lendloop <no-reply@lendloop.example>", "to": ["kim@example.com"],
					 "subject": "Reset your password", "text": "Open the link."}""", JsonCompareMode.STRICT))
			.andRespond(withSuccess("{\"id\": \"x\"}", MediaType.APPLICATION_JSON));

		sender.send(FROM, "kim@example.com", "Reset your password", "Open the link.", null);

		server.verify();
	}

	@Test
	void aRefusalIsAMailExceptionWithTheStatusAndTheProvidersMessage() {
		server.expect(requestTo(BASE + "/emails"))
			.andRespond(withStatus(HttpStatus.UNPROCESSABLE_CONTENT).contentType(MediaType.APPLICATION_JSON)
				.body("{\"statusCode\": 422, \"name\": \"validation_error\",\n \"message\": \"Invalid `to` field.\"}"));

		assertThatExceptionOfType(MailSendException.class)
			.isThrownBy(() -> sender.send(FROM, "not-an-address", "Hi", "Text", null))
			.withMessageContainingAll("not-an-address", "HTTP 422", "validation_error", "Invalid `to` field.")
			.withMessageNotContaining(KEY);
	}

	@Test
	void aWrongKeyIsAMailException() {
		server.expect(requestTo(BASE + "/emails"))
			.andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
				.body("{\"statusCode\": 401, \"name\": \"missing_api_key\", \"message\": \"Missing API key\"}"));

		assertThatExceptionOfType(MailException.class)
			.isThrownBy(() -> sender.send(FROM, "sam@example.com", "Hi", "Text", null))
			.withMessageContaining("HTTP 401");
	}

	@Test
	void aServerErrorIsAMailExceptionAndALongErrorPageIsShortened() {
		server.expect(requestTo(BASE + "/emails")).andRespond(withServerError().body("<html>" + "x".repeat(5000)));

		assertThatExceptionOfType(MailSendException.class)
			.isThrownBy(() -> sender.send(FROM, "sam@example.com", "Hi", "Text", null))
			.withMessageContaining("HTTP 500")
			.satisfies(e -> assertThat(e.getMessage()).hasSizeLessThan(400));
	}

	@Test
	void theTransportNeedsAKey() {
		assertThatIllegalStateException().isThrownBy(() -> new ResendMailSender(RestClient.builder(), BASE, " "))
			.withMessageContaining("RESEND_API_KEY");
		assertThatIllegalStateException().isThrownBy(() -> new ResendMailSender(RestClient.builder(), BASE, null))
			.withMessageContaining("RESEND_API_KEY");
	}

	// With the real JDK HTTP client: the bytes on the wire are UTF-8 JSON.
	@Test
	void theRealClientSendsUtf8Json() throws Exception {
		AtomicReference<String> body = new AtomicReference<>();
		AtomicReference<String> auth = new AtomicReference<>();
		AtomicReference<String> type = new AtomicReference<>();
		HttpServer fake = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		fake.createContext("/emails", exchange -> {
			body.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
			auth.set(exchange.getRequestHeaders().getFirst("Authorization"));
			type.set(exchange.getRequestHeaders().getFirst("Content-Type"));
			byte[] answer = "{\"id\":\"1\"}".getBytes(StandardCharsets.UTF_8);
			exchange.sendResponseHeaders(200, answer.length);
			exchange.getResponseBody().write(answer);
			exchange.close();
		});
		fake.start();
		try {
			ResendMailSender real = new ResendMailSender(
					RestClient.builder().requestFactory(ResendMailSender.withTimeout(Duration.ofSeconds(5))),
					"http://127.0.0.1:" + fake.getAddress().getPort(), KEY);

			real.send(FROM, "eva@example.com", "Zítra máte vrátit „Catan“", "Ahoj Evo,\nžluťoučký kůň.", null);
		}
		finally {
			fake.stop(0);
		}
		assertThat(auth.get()).isEqualTo("Bearer " + KEY);
		assertThat(type.get()).startsWith("application/json");
		assertThat(body.get()).contains("\"subject\":\"Zítra máte vrátit „Catan“\"")
			.contains("\"text\":\"Ahoj Evo,\\nžluťoučký kůň.\"")
			.doesNotContain("headers")
			.doesNotContain("html");
	}

	// A provider that doesn't answer must fail the email, not hang the page that sends it.
	@Test
	void aProviderThatDoesNotAnswerTimesOut() throws Exception {
		CountDownLatch release = new CountDownLatch(1);
		HttpServer fake = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
		fake.createContext("/emails", exchange -> {
			try {
				release.await(10, TimeUnit.SECONDS);
			}
			catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
			exchange.close();
		});
		fake.start();
		try {
			ResendMailSender slow = new ResendMailSender(
					RestClient.builder().requestFactory(ResendMailSender.withTimeout(Duration.ofMillis(300))),
					"http://127.0.0.1:" + fake.getAddress().getPort(), KEY);
			long start = System.nanoTime();

			assertThatExceptionOfType(MailSendException.class)
				.isThrownBy(() -> slow.send(FROM, "sam@example.com", "Hi", "Text", null))
				.withMessageContaining("Could not reach Resend");
			assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
		}
		finally {
			release.countDown();
			fake.stop(0);
		}
	}

	@Test
	void anUnreachableProviderIsAMailException() throws IOException {
		int closedPort;
		try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
			closedPort = socket.getLocalPort();
		}
		ResendMailSender unreachable = new ResendMailSender(
				RestClient.builder().requestFactory(ResendMailSender.withTimeout(Duration.ofSeconds(2))),
				"http://127.0.0.1:" + closedPort, KEY);

		assertThatExceptionOfType(MailSendException.class)
			.isThrownBy(() -> unreachable.send(FROM, "sam@example.com", "Hi", "Text", null))
			.withMessageContaining("Could not reach Resend");
	}

	@Test
	void theTimeoutMatchesTheSmtpOnes() {
		assertThat(ResendMailSender.TIMEOUT).isEqualTo(Duration.ofSeconds(10));
	}
}
