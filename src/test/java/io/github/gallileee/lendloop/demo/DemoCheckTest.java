package io.github.gallileee.lendloop.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gallileee.lendloop.LendloopApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.mock.env.MockEnvironment;

class DemoCheckTest {

	private static final String MEMORY = "jdbc:h2:mem:lendloop-demo;MODE=PostgreSQL";
	private static final String POSTGRES = "jdbc:postgresql://db.invalid:5432/lendloop";

	// The whole app, with everything the prod profile asks for, so only the demo can be the reason.
	@Test
	void theAppRefusesToStartWithDemoAndProd() {
		for (String profiles : new String[] { "demo,prod", "prod,demo" }) {
			assertThatThrownBy(() -> SpringApplication.run(LendloopApplication.class,
					"--spring.profiles.active=" + profiles, "--spring.datasource.url=" + POSTGRES,
					"--spring.mail.host=smtp.invalid", "--lendloop.base-url=https://lendloop.invalid",
					"--lendloop.unsubscribe.secret=0123456789abcdef0123456789abcdef", "--server.port=0"))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("demo profile")
				.hasMessageContaining("prod");
		}
	}

	// prod's own check would otherwise answer first and ask for a mail server.
	@Test
	void demoAndProdWithoutSettingsNamesTheDemoAsTheProblem() {
		assertThatThrownBy(() -> SpringApplication.run(LendloopApplication.class, "--spring.profiles.active=demo,prod",
				"--server.port=0"))
			.hasMessageContaining("demo profile")
			.hasMessageNotContaining("SPRING_MAIL_HOST");
	}

	// SPRING_DATASOURCE_URL in the environment wins over application-demo.properties.
	@Test
	void demoRefusesEveryDatabaseThatOutlivesIt() {
		for (String url : new String[] { POSTGRES, "jdbc:h2:file:./data/lendloop", "jdbc:h2:./data/lendloop", "" }) {
			assertThatThrownBy(() -> check(url, "demo")).as(url)
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("SPRING_DATASOURCE_URL");
		}
	}

	@Test
	void demoInMemoryStartsAndOtherProfilesAreNotChecked() {
		assertThatCode(() -> check(MEMORY, "demo")).doesNotThrowAnyException();
		assertThatCode(() -> check(POSTGRES, "prod")).doesNotThrowAnyException();
		assertThatCode(() -> check(POSTGRES)).doesNotThrowAnyException();
	}

	// Scans the package the way the app does, so a new demo component without a profile fails here.
	@Test
	void nothingOfTheDemoIsLoadedOutsideItsProfile() {
		assertThat(demoComponents()).isZero();
		assertThat(demoComponents("prod")).isZero();
		assertThat(demoComponents("demo", "prod")).isZero();
		assertThat(demoComponents("demo")).isEqualTo(2);
	}

	private static int demoComponents(String... profiles) {
		var scanner = new ClassPathScanningCandidateComponentProvider(true, environment("", profiles));
		return scanner.findCandidateComponents("io.github.gallileee.lendloop.demo").size();
	}

	private static void check(String url, String... profiles) {
		new DemoCheck().onApplicationEvent(new ApplicationEnvironmentPreparedEvent(null, new SpringApplication(),
				new String[0], environment(url, profiles)));
	}

	private static MockEnvironment environment(String url, String... profiles) {
		MockEnvironment environment = new MockEnvironment().withProperty("spring.datasource.url", url);
		environment.setActiveProfiles(profiles);
		return environment;
	}
}
