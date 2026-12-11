package io.github.gallileee.lendloop.mail;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.mail.MailSendException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

// Sends the app's emails through Resend's HTTP API instead of SMTP, for hosts that block SMTP
// ports (Render's free web services block 25, 465 and 587). On with MAIL_TRANSPORT=http.
//   POST {base-url}/emails, Authorization: Bearer <RESEND_API_KEY>, a JSON body
//   https://resend.com/docs/api-reference/emails/send-email
// Every failure (an error status, a timeout, no connection) is a MailSendException, the same kind
// of MailException the SMTP sender throws, so callers' catch-and-log paths work unchanged.
@Component
@ConditionalOnProperty(name = "lendloop.mail.transport", havingValue = "http")
public class ResendMailSender {

	// Like the SMTP timeouts in application-prod.properties: emails are sent while a page waits.
	static final Duration TIMEOUT = Duration.ofSeconds(10);

	// The provider's error message is kept for the log, but not a whole HTML error page.
	private static final int MAX_ERROR_BODY = 300;

	private final RestClient http;

	@Autowired
	ResendMailSender(@Value("${lendloop.mail.resend.base-url:https://api.resend.com}") String baseUrl,
			@Value("${lendloop.mail.resend.api-key:}") String apiKey) {
		this(RestClient.builder().requestFactory(withTimeout(TIMEOUT)), baseUrl, apiKey);
	}

	// For tests: a MockRestServiceServer bound to the builder, or a short timeout.
	ResendMailSender(RestClient.Builder builder, String baseUrl, String apiKey) {
		if (apiKey == null || apiKey.isBlank()) {
			throw new IllegalStateException(
					"MAIL_TRANSPORT=http needs RESEND_API_KEY (an API key from https://resend.com/api-keys)");
		}
		this.http = builder.baseUrl(baseUrl)
			.defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + apiKey.strip())
			.build();
	}

	static JdkClientHttpRequestFactory withTimeout(Duration timeout) {
		JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
				HttpClient.newBuilder().connectTimeout(timeout).build());
		factory.setReadTimeout(timeout);
		return factory;
	}

	// `unsubscribeUrl` as in Mailer.send: null for emails someone asked for.
	public void send(String from, String to, String subject, String text, String unsubscribeUrl) {
		Map<String, String> headers = new LinkedHashMap<>();
		if (unsubscribeUrl != null) {
			// The same RFC 2369 + RFC 8058 headers the SMTP path sets (see Mailer).
			headers.put("List-Unsubscribe", "<" + unsubscribeUrl + ">");
			headers.put("List-Unsubscribe-Post", "List-Unsubscribe=One-Click");
		}
		try {
			http.post()
				.uri("/emails")
				.contentType(MediaType.APPLICATION_JSON)
				.accept(MediaType.APPLICATION_JSON)
				.body(new Email(from, List.of(to), subject, text, headers))
				.retrieve()
				.toBodilessEntity();
		}
		catch (RestClientResponseException e) {
			throw new MailSendException("Resend refused the email to " + to + ": HTTP " + e.getStatusCode().value()
					+ " " + shortened(e.getResponseBodyAsString(StandardCharsets.UTF_8)), e);
		}
		catch (RestClientException e) {
			throw new MailSendException("Could not reach Resend to send the email to " + to, e);
		}
	}

	private static String shortened(String body) {
		String oneLine = body.replaceAll("\\s+", " ").strip();
		return oneLine.length() <= MAX_ERROR_BODY ? oneLine : oneLine.substring(0, MAX_ERROR_BODY) + "…";
	}

	// The request body. Plain text only ("text", no "html"), like every email the app sends. No
	// "headers" key when there are none.
	record Email(String from, List<String> to, String subject, String text,
			@JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, String> headers) {
	}
}
