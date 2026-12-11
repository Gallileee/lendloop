package io.github.gallileee.lendloop;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

// With the prod profile (set by the Dockerfile), the app refuses to start when a setting that only
// matters in a deployment is missing. Without it the app would run, but quietly: data in an H2
// file the next redeploy wipes, sign-up confirmations only in the log, links in emails pointing at
// localhost, unsubscribe links that break on every restart. All problems are listed at once, so a
// deployment is fixed in one round.
@Component
@Profile("prod")
class ProductionCheck {

	ProductionCheck(@Value("${spring.datasource.url:}") String datasourceUrl,
			@Value("${spring.mail.host:}") String mailHost,
			@Value("${lendloop.base-url:}") String baseUrl,
			@Value("${lendloop.unsubscribe.secret:}") String unsubscribeSecret) {
		List<String> problems = problems(datasourceUrl, mailHost, baseUrl, unsubscribeSecret);
		if (!problems.isEmpty()) {
			throw new IllegalStateException("Lendloop can't start with the prod profile:\n - "
					+ String.join("\n - ", problems) + "\nSee docs/DEPLOY.md.");
		}
	}

	static List<String> problems(String datasourceUrl, String mailHost, String baseUrl, String unsubscribeSecret) {
		List<String> problems = new ArrayList<>();
		if (blank(datasourceUrl) || datasourceUrl.startsWith("jdbc:h2:")) {
			problems.add("SPRING_DATASOURCE_URL must point at PostgreSQL: the default H2 database lives on the "
					+ "container's disk, which a redeploy wipes");
		}
		if (blank(mailHost)) {
			problems.add("SPRING_MAIL_HOST is not set: sign-up confirmations and password resets would only "
					+ "reach the log");
		}
		if (blank(baseUrl) || !baseUrl.strip().toLowerCase(Locale.ROOT).startsWith("https://")) {
			problems.add("BASE_URL must be the app's public https:// address (used in links in emails)");
		}
		if (blank(unsubscribeSecret)) {
			problems.add("UNSUBSCRIBE_SECRET is not set: unsubscribe links in sent emails would break on every "
					+ "restart (openssl rand -base64 32)");
		}
		return problems;
	}

	private static boolean blank(String value) {
		return value == null || value.isBlank();
	}
}
