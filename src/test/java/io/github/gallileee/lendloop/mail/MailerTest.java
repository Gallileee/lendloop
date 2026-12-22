package io.github.gallileee.lendloop.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import jakarta.mail.SendFailedException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.HttpClientErrorException;

class MailerTest {

	private final StaticListableBeanFactory none = new StaticListableBeanFactory();

	private Mailer mailer(String transport) {
		return new Mailer(none.getBeanProvider(JavaMailSender.class), none.getBeanProvider(ResendMailSender.class),
				transport, "Lendloop <no-reply@lendloop.local>");
	}

	// A typo in MAIL_TRANSPORT must stop the app, not quietly write every email to the log.
	@Test
	void anUnknownTransportStopsTheApp() {
		assertThatIllegalStateException().isThrownBy(() -> mailer("htpp")).withMessageContaining("htpp");
		assertThatIllegalStateException().isThrownBy(() -> mailer("SMTP"));
	}

	@Test
	void smtpHttpAndEmptyAreAccepted() {
		assertThatCode(() -> mailer("smtp")).doesNotThrowAnyException();
		assertThatCode(() -> mailer("http")).doesNotThrowAnyException();
		assertThatCode(() -> mailer("")).doesNotThrowAnyException();
	}

	// A provider's answer and an SMTP server's both repeat the address, here a quoted one.
	@Test
	void theReasonForTheLogSaysWhatFailedButNeverRepeatsAMessage() {
		String address = "\"jan novak\"@example.com";
		var refused = new MailSendException("Resend refused the email to " + address,
				HttpClientErrorException.create(HttpStatus.UNPROCESSABLE_CONTENT, address, HttpHeaders.EMPTY, null, null));
		var smtp = new MailSendException(Map.of(address, new SendFailedException("550 " + address)));

		assertThat(Mailer.reason(refused)).isEqualTo("MailSendException, UnprocessableContent (HTTP 422)");
		assertThat(Mailer.reason(smtp)).isEqualTo("MailSendException, SendFailedException");
	}

	// No sender of either kind (the local default): the email goes to the log, nothing throws.
	@Test
	void withoutAnySenderTheEmailIsOnlyLogged() {
		assertThatCode(() -> mailer("smtp").send("sam@example.com", "Hi", "Text", null)).doesNotThrowAnyException();
	}
}
