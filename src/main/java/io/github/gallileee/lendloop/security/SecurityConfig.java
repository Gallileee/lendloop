package io.github.gallileee.lendloop.security;

import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.UploadLimitFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.ObjectPostProcessor;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.rememberme.RememberMeAuthenticationFilter;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

@Configuration
public class SecurityConfig {

	// Everything needs a login except sign-up, login, the stylesheet and the icon.
	// CSRF protection stays on; Thymeleaf adds the token to every POST form.
	@Bean
	SecurityFilterChain securityFilterChain(HttpSecurity http, LoginThrottle loginThrottle, AppUserRepository users,
			RememberedLogins rememberedLogins, @Value("${server.servlet.session.cookie.secure:false}") boolean secureCookies)
			throws Exception {
		http
			.authorizeHttpRequests(auth -> auth
				.requestMatchers("/login", "/register", "/css/**", "/favicon.svg", "/error").permitAll()
				// Getting back into an account without its password.
				.requestMatchers("/forgot-password", "/forgot-password/sent", "/reset-password").permitAll()
				// Confirmation links (sign-up, email change) may be opened in a browser that isn't logged in.
				.requestMatchers("/verify-email", "/change-email").permitAll()
				// Unsubscribe links are signed per user (UnsubscribeLinks) and work without a login.
				.requestMatchers("/unsubscribe").permitAll()
				// Calendar apps can't log in: the random token in the link is the key (CalendarService).
				.requestMatchers("/calendar/*").permitAll()
				.anyRequest().authenticated())
			// After login, go back to the page that asked for it (e.g. an invite link), else to /items.
			.formLogin(form -> form
				.loginPage("/login")
				.usernameParameter("email")
				.successHandler(countingSuccessHandler(loginThrottle))
				.failureHandler(countingFailureHandler(loginThrottle))
				.permitAll())
			.rememberMe(remember -> remember
				.rememberMeServices(rememberedLogins)
				.key(RememberedLogins.PROVIDER_KEY)
				.withObjectPostProcessor(keepingTheCsrfToken()))
			// Too many failed logins: refused before the password is checked (after the CSRF check).
			.addFilterBefore(new LoginThrottleFilter(loginThrottle), UsernamePasswordAuthenticationFilter.class)
			// An upload over the server's limit has lost its CSRF token: answered before that check.
			.addFilterBefore(new UploadLimitFilter(), CsrfFilter.class)
			// Sessions from before a password change or "log out everywhere" end here.
			.addFilterBefore(new SessionVersionFilter(users), AuthorizationFilter.class)
			// RFC 8058: the mail provider POSTs to the unsubscribe link without cookies, so it can't
			// send a CSRF token. The signature in the link already proves it came from our email.
			.csrf(csrf -> csrf.csrfTokenRepository(csrfCookie(secureCookies)).ignoringRequestMatchers("/unsubscribe"))
			.exceptionHandling(errors -> errors.accessDeniedHandler(new StaleFormHandler(rememberedLogins)))
			.logout(logout -> logout.logoutSuccessUrl("/login?logout"))
			// Invite tokens are in URLs; never send them to other sites in the Referer header.
			.headers(headers -> headers.referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.SAME_ORIGIN)));
		return http.build();
	}

	// The CSRF token is in a cookie, not in the session, so a form that was open while the server restarted can
	// still be sent. Pages still get it masked anew each time. It lasts as long as a remembered login: tabs the
	// browser restores would otherwise each get a token of their own, and only the last one would work.
	private static CookieCsrfTokenRepository csrfCookie(boolean secure) {
		CookieCsrfTokenRepository tokens = new CookieCsrfTokenRepository();
		tokens.setCookieName(RememberedLogins.cookieName("lendloop-csrf", secure));
		tokens.setCookiePath("/");
		tokens.setCookieCustomizer(cookie -> {
			cookie.secure(secure).sameSite("Lax");
			boolean removing = cookie.build().getValue().isEmpty();
			if (!removing) {
				cookie.maxAge(RememberedLogins.VALIDITY);
			}
		});
		return tokens;
	}

	// Logging in changes the CSRF token. Coming back from the cookie (RememberedLogins) must not: the first tab
	// to come back would make the forms in the others stale. The session id changes as at a login.
	private static ObjectPostProcessor<RememberMeAuthenticationFilter> keepingTheCsrfToken() {
		return new ObjectPostProcessor<>() {
			@Override
			public <F extends RememberMeAuthenticationFilter> F postProcess(F filter) {
				filter.setSessionAuthenticationStrategy(new ChangeSessionIdAuthenticationStrategy());
				return filter;
			}
		};
	}

	// What defaultSuccessUrl("/items") did (back to the saved page, else /items), and the email's
	// failed attempts are forgotten.
	private static AuthenticationSuccessHandler countingSuccessHandler(LoginThrottle throttle) {
		SavedRequestAwareAuthenticationSuccessHandler redirect = new SavedRequestAwareAuthenticationSuccessHandler();
		redirect.setDefaultTargetUrl("/items");
		return (request, response, authentication) -> {
			throttle.recordSuccess(request.getParameter("email"));
			redirect.onAuthenticationSuccess(request, response, authentication);
		};
	}

	// Counts the failure. The attempt that reaches the limit already says "too many attempts", so
	// the next one isn't a surprise.
	private static AuthenticationFailureHandler countingFailureHandler(LoginThrottle throttle) {
		return (request, response, exception) -> {
			String email = request.getParameter("email");
			throttle.recordFailure(email, request.getRemoteAddr());
			boolean blocked = throttle.blockedFor(email, request.getRemoteAddr()).isPresent();
			response.sendRedirect(request.getContextPath() + (blocked ? "/login?blocked" : "/login?error"));
		};
	}

	// BCrypt, stored with a {bcrypt} prefix so the algorithm can be upgraded later without a migration.
	@Bean
	PasswordEncoder passwordEncoder() {
		return PasswordEncoderFactories.createDelegatingPasswordEncoder();
	}
}
