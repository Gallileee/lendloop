package io.github.gallileee.lendloop.demo;

import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Profiles;

// The demo profile creates accounts whose password is on the login page, so the app refuses to start
// it together with prod, or on any database that would still be there after the demo ends
// (SPRING_DATASOURCE_URL wins over application-demo.properties).
//
// Like ProductionCheck, it runs before any bean exists, so a wrong database is never connected to.
// It goes first: with both profiles on, the answer is "turn the demo off", not a list of what prod needs.
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class DemoCheck implements ApplicationListener<ApplicationEnvironmentPreparedEvent> {

	@Override
	public void onApplicationEvent(ApplicationEnvironmentPreparedEvent event) {
		ConfigurableEnvironment env = event.getEnvironment();
		if (!env.acceptsProfiles(Profiles.of("demo"))) {
			return;
		}
		if (env.acceptsProfiles(Profiles.of("prod"))) {
			throw new IllegalStateException("Lendloop can't start with the demo profile and prod together: "
					+ "the demo's accounts have a public password. Remove one from SPRING_PROFILES_ACTIVE.");
		}
		if (!env.getProperty("spring.datasource.url", "").startsWith("jdbc:h2:mem:")) {
			throw new IllegalStateException("Lendloop's demo profile only runs on its own in-memory database: "
					+ "its accounts have a public password. Unset SPRING_DATASOURCE_URL.");
		}
	}
}
