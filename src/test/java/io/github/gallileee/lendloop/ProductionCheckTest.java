package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.mock.env.MockEnvironment;

import org.junit.jupiter.api.Test;

class ProductionCheckTest {

	private static final String POSTGRES = "jdbc:postgresql://db.example:5432/lendloop?sslmode=require";
	private static final String MAIL = "smtp.example";
	private static final String URL = "https://lendloop.example";
	private static final String SECRET = "0123456789abcdef0123456789abcdef";
	private static final String KEY = "re_0123456789";

	@Test
	void aCompleteSetupHasNoProblems() {
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", MAIL, null, URL, SECRET)).isEmpty();
	}

	@Test
	void anH2DatabaseIsRefusedWhetherFileOrMemory() {
		assertThat(
				ProductionCheck.problems("jdbc:h2:file:./data/lendloop;MODE=PostgreSQL", "smtp", MAIL, null, URL, SECRET))
			.singleElement().asString().contains("SPRING_DATASOURCE_URL");
		assertThat(ProductionCheck.problems("jdbc:h2:mem:x", "smtp", MAIL, null, URL, SECRET))
			.singleElement().asString().contains("SPRING_DATASOURCE_URL");
	}

	@Test
	void aMissingMailServerIsRefused() {
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", null, null, URL, SECRET))
			.singleElement().asString().contains("SPRING_MAIL_HOST");
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", "  ", null, URL, SECRET))
			.singleElement().asString().contains("SPRING_MAIL_HOST");
	}

	// MAIL_TRANSPORT unset (or empty) is smtp, which still needs the mail server.
	@Test
	void noTransportMeansSmtp() {
		assertThat(ProductionCheck.problems(POSTGRES, null, MAIL, null, URL, SECRET)).isEmpty();
		assertThat(ProductionCheck.problems(POSTGRES, null, null, KEY, URL, SECRET))
			.singleElement().asString().contains("SPRING_MAIL_HOST");
		assertThat(ProductionCheck.problems(POSTGRES, "", null, null, URL, SECRET))
			.singleElement().asString().contains("SPRING_MAIL_HOST");
	}

	// Resend's API instead of SMTP: the key is needed, a mail server isn't.
	@Test
	void theHttpTransportNeedsTheApiKeyButNoMailServer() {
		assertThat(ProductionCheck.problems(POSTGRES, "http", null, KEY, URL, SECRET)).isEmpty();
		assertThat(ProductionCheck.problems(POSTGRES, "http", MAIL, null, URL, SECRET))
			.singleElement().asString().contains("RESEND_API_KEY").doesNotContain("SPRING_MAIL_HOST");
		assertThat(ProductionCheck.problems(POSTGRES, "http", null, " ", URL, SECRET))
			.singleElement().asString().contains("RESEND_API_KEY");
	}

	@Test
	void anUnknownTransportIsRefused() {
		assertThat(ProductionCheck.problems(POSTGRES, "htpp", MAIL, KEY, URL, SECRET))
			.singleElement().asString().contains("MAIL_TRANSPORT").contains("htpp");
	}

	@Test
	void theBaseUrlMustBeHttps() {
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", MAIL, null, "http://lendloop.example", SECRET))
			.singleElement().asString().contains("BASE_URL");
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", MAIL, null, "", SECRET))
			.singleElement().asString().contains("BASE_URL");
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", MAIL, null, "HTTPS://Lendloop.example/", SECRET)).isEmpty();
	}

	@Test
	void aMissingUnsubscribeSecretIsRefused() {
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", MAIL, null, URL, ""))
			.singleElement().asString().contains("UNSUBSCRIBE_SECRET");
		assertThat(ProductionCheck.problems(POSTGRES, "smtp", MAIL, null, URL, null))
			.singleElement().asString().contains("UNSUBSCRIBE_SECRET");
	}

	@Test
	void startupNamesEveryProblemAtOnce() {
		List<String> all = ProductionCheck.problems("jdbc:h2:mem:x", "smtp", "", null, "http://localhost:8080", "");
		assertThat(all).hasSize(4);
		assertThat(ProductionCheck.problems("jdbc:h2:mem:x", "http", "", "", "http://localhost:8080", ""))
			.hasSize(4)
			.anySatisfy(problem -> assertThat(problem).contains("RESEND_API_KEY"));
	}

	// The check runs when the environment is ready, before any bean: a wrong database must not be
	// connected to or migrated first (the H2 default even fails on its own in the container).
	@Test
	void theProdProfileRefusesToStartWithEveryProblemNamed() {
		MockEnvironment prod = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:h2:file:./data/x");
		prod.setActiveProfiles("prod");
		assertThatThrownBy(() -> new ProductionCheck().onApplicationEvent(prepared(prod)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContainingAll("SPRING_DATASOURCE_URL", "SPRING_MAIL_HOST", "BASE_URL", "UNSUBSCRIBE_SECRET");
	}

	@Test
	void theProdProfileStartsWhenEverythingIsSet() {
		MockEnvironment prod = new MockEnvironment().withProperty("spring.datasource.url", POSTGRES)
			.withProperty("spring.mail.host", MAIL)
			.withProperty("lendloop.base-url", URL)
			.withProperty("lendloop.unsubscribe.secret", SECRET);
		prod.setActiveProfiles("prod");
		assertThatCode(() -> new ProductionCheck().onApplicationEvent(prepared(prod))).doesNotThrowAnyException();
	}

	@Test
	void theProdProfileStartsWithTheHttpTransportAndNoMailServer() {
		MockEnvironment prod = new MockEnvironment().withProperty("spring.datasource.url", POSTGRES)
			.withProperty("lendloop.mail.transport", "http")
			.withProperty("lendloop.mail.resend.api-key", KEY)
			.withProperty("lendloop.base-url", URL)
			.withProperty("lendloop.unsubscribe.secret", SECRET);
		prod.setActiveProfiles("prod");
		assertThatCode(() -> new ProductionCheck().onApplicationEvent(prepared(prod))).doesNotThrowAnyException();

		prod.setProperty("lendloop.mail.resend.api-key", "");
		assertThatThrownBy(() -> new ProductionCheck().onApplicationEvent(prepared(prod)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("RESEND_API_KEY")
			.hasMessageNotContaining("SPRING_MAIL_HOST");
	}

	@Test
	void otherProfilesAreNotChecked() {
		MockEnvironment local = new MockEnvironment().withProperty("spring.datasource.url", "jdbc:h2:mem:x");
		assertThatCode(() -> new ProductionCheck().onApplicationEvent(prepared(local))).doesNotThrowAnyException();
	}

	private static ApplicationEnvironmentPreparedEvent prepared(MockEnvironment environment) {
		return new ApplicationEnvironmentPreparedEvent(null, new SpringApplication(), new String[0], environment);
	}
}
