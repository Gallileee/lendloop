package io.github.gallileee.lendloop;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

// With the prod profile (set by the Dockerfile), the app refuses to start when a setting that only
// matters in a deployment is missing. Without it the app would run, but quietly: data in an H2
// file the next redeploy wipes, sign-up confirmations only in the log, links in emails pointing at
// localhost, unsubscribe links that break on every restart. All problems are listed at once, so a
// deployment is fixed in one round.
//
// It listens for the prepared environment (registered in META-INF/spring.factories) instead of being
// a bean, so it runs after application*.properties are read but before any bean exists: a wrong
// database is never connected to or migrated first.
public class ProductionCheck implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

	@Override
	public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
		ConfigurableEnvironment env = event.getEnvironment();
		if (!env.acceptsProfiles(Profiles.of("prod"))) {
			return;
		}
		List<String> problems = problems(env.getProperty("spring.datasource.url"),
				env.getProperty("lendloop.mail.transport"), env.getProperty("spring.mail.host"),
				env.getProperty("lendloop.mail.resend.api-key"), env.getProperty("lendloop.base-url"),
				env.getProperty("lendloop.unsubscribe.secret"));
		if (!problems.isEmpty()) {
			throw new IllegalStateException("Lendloop can't start with the prod profile:\n - "
					+ String.join("\n - ", problems) + "\nSee docs/DEPLOY.md.");
		}
	}

	// `mailTransport` smtp needs a mail server, http an API key (see Mailer); unset means smtp.
	static List<String> problems(String datasourceUrl, String mailTransport, String mailHost, String resendApiKey,
			String baseUrl, String unsubscribeSecret) {
		List<String> problems = new ArrayList<>();
		if (blank(datasourceUrl) || datasourceUrl.startsWith("jdbc:h2:")) {
			problems.add("SPRING_DATASOURCE_URL must point at PostgreSQL: the default H2 database lives on the "
					+ "container's disk, which a redeploy wipes");
		}
		String transport = blank(mailTransport) ? "smtp" : mailTransport;
		if (transport.equals("smtp") && blank(mailHost)) {
			problems.add("SPRING_MAIL_HOST is not set: sign-up confirmations and password resets would only "
					+ "reach the log (or set MAIL_TRANSPORT=http and RESEND_API_KEY to send through Resend)");
		}
		else if (transport.equals("http") && blank(resendApiKey)) {
			problems.add("RESEND_API_KEY is not set: MAIL_TRANSPORT=http sends emails through Resend's API, "
					+ "which needs a key");
		}
		else if (!transport.equals("smtp") && !transport.equals("http")) {
			problems.add("MAIL_TRANSPORT must be smtp or http, not \"" + transport + "\"");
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
