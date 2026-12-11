package io.github.gallileee.lendloop.mail;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mail.javamail.JavaMailSender;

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

	// No sender of either kind (the local default): the email goes to the log, nothing throws.
	@Test
	void withoutAnySenderTheEmailIsOnlyLogged() {
		assertThatCode(() -> mailer("smtp").send("sam@example.com", "Hi", "Text", null)).doesNotThrowAnyException();
	}
}
