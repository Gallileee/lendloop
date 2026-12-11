package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

class ProductionCheckTest {

	private static final String POSTGRES = "jdbc:postgresql://db.example:5432/lendloop?sslmode=require";
	private static final String MAIL = "smtp.example";
	private static final String URL = "https://lendloop.example";
	private static final String SECRET = "0123456789abcdef0123456789abcdef";

	@Test
	void aCompleteSetupHasNoProblems() {
		assertThat(ProductionCheck.problems(POSTGRES, MAIL, URL, SECRET)).isEmpty();
		assertThatCode(() -> new ProductionCheck(POSTGRES, MAIL, URL, SECRET)).doesNotThrowAnyException();
	}

	@Test
	void anH2DatabaseIsRefusedWhetherFileOrMemory() {
		assertThat(ProductionCheck.problems("jdbc:h2:file:./data/lendloop;MODE=PostgreSQL", MAIL, URL, SECRET))
			.singleElement().asString().contains("SPRING_DATASOURCE_URL");
		assertThat(ProductionCheck.problems("jdbc:h2:mem:x", MAIL, URL, SECRET))
			.singleElement().asString().contains("SPRING_DATASOURCE_URL");
	}

	@Test
	void aMissingMailServerIsRefused() {
		assertThat(ProductionCheck.problems(POSTGRES, null, URL, SECRET))
			.singleElement().asString().contains("SPRING_MAIL_HOST");
		assertThat(ProductionCheck.problems(POSTGRES, "  ", URL, SECRET))
			.singleElement().asString().contains("SPRING_MAIL_HOST");
	}

	@Test
	void theBaseUrlMustBeHttps() {
		assertThat(ProductionCheck.problems(POSTGRES, MAIL, "http://lendloop.example", SECRET))
			.singleElement().asString().contains("BASE_URL");
		assertThat(ProductionCheck.problems(POSTGRES, MAIL, "", SECRET))
			.singleElement().asString().contains("BASE_URL");
		assertThat(ProductionCheck.problems(POSTGRES, MAIL, "HTTPS://Lendloop.example/", SECRET)).isEmpty();
	}

	@Test
	void aMissingUnsubscribeSecretIsRefused() {
		assertThat(ProductionCheck.problems(POSTGRES, MAIL, URL, ""))
			.singleElement().asString().contains("UNSUBSCRIBE_SECRET");
		assertThat(ProductionCheck.problems(POSTGRES, MAIL, URL, null))
			.singleElement().asString().contains("UNSUBSCRIBE_SECRET");
	}

	@Test
	void startupNamesEveryProblemAtOnce() {
		List<String> all = ProductionCheck.problems("jdbc:h2:mem:x", "", "http://localhost:8080", "");
		assertThat(all).hasSize(4);
		assertThatThrownBy(() -> new ProductionCheck("jdbc:h2:mem:x", "", "http://localhost:8080", ""))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContainingAll("SPRING_DATASOURCE_URL", "SPRING_MAIL_HOST", "BASE_URL", "UNSUBSCRIBE_SECRET");
	}
}
