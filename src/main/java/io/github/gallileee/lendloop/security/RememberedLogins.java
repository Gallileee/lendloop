package io.github.gallileee.lendloop.security;

import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.RememberMeAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.web.authentication.RememberMeServices;
import org.springframework.security.web.authentication.logout.LogoutHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.WebUtils;

// "Keep me logged in on this device": a cookie that logs the browser in again when its session is gone,
// because the server restarted (sessions are in memory) or the browser was closed.
//
// - The cookie holds a random key (OneTimeTokens); the database only has its hash.
// - It works for 30 days from the login, and for as long as the account's session version is the one it had
//   then. So whatever ends sessions (SessionVersionFilter) ends these too.
// - The key isn't changed on use: tabs that come back together after a restart would log each other out.
//
// Spring's own two versions aren't used: "log out everywhere else" wouldn't end them, and one of them stores
// keys that can be read. Why in full: docs/plans/2027-01-01-stay-logged-in.md.
@Service
public class RememberedLogins implements RememberMeServices, LogoutHandler {

	static final Duration VALIDITY = Duration.ofDays(30);

	// The name of the checkbox on the login page.
	static final String PARAMETER = "remember";

	// Spring Security checks that a RememberMeAuthenticationToken was made by this app; it never leaves it.
	static final String PROVIDER_KEY = UUID.randomUUID().toString();

	private final RememberedLoginRepository logins;
	private final AppUserRepository users;
	private final Clock clock;
	private final boolean secure;
	private final String cookieName;

	RememberedLogins(RememberedLoginRepository logins, AppUserRepository users, Clock clock,
			@Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
		this.logins = logins;
		this.users = users;
		this.clock = clock;
		this.secure = secure;
		this.cookieName = cookieName("lendloop-login", secure);
	}

	// Browsers accept a __Host- cookie only over HTTPS and from this very host, so another site on a
	// neighbouring subdomain can't plant one. It needs the path "/" and no domain.
	static String cookieName(String name, boolean secure) {
		return secure ? "__Host-" + name : name;
	}

	// For a request without a session.
	@Override
	@Transactional(readOnly = true)
	public Authentication autoLogin(HttpServletRequest request, HttpServletResponse response) {
		if (!isCookieIn(request)) {
			return null;
		}
		Optional<RememberedLogin> login = find(request).filter(found -> found.isValidAt(clock.instant()));
		if (login.isEmpty()) {
			removeCookie(response);
			return null;
		}
		AppUserDetails details = AppUserDetails.from(login.get().getUser());
		return new RememberMeAuthenticationToken(PROVIDER_KEY, details, details.getAuthorities());
	}

	// Whoever was remembered here before isn't any more, also when the box isn't ticked: the browser must not
	// turn back into theirs.
	@Override
	@Transactional
	public void loginSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
		forget(request, response);
		if (request.getParameter(PARAMETER) != null && authentication.getPrincipal() instanceof AppUserDetails me) {
			Instant now = clock.instant();
			logins.deleteExpired(now);
			remember(users.getReferenceById(me.id()), me.sessionVersion(), now.plus(VALIDITY), response);
		}
	}

	@Override
	@Transactional
	public void loginFail(HttpServletRequest request, HttpServletResponse response) {
		forget(request, response);
	}

	@Override
	@Transactional
	public void logout(HttpServletRequest request, HttpServletResponse response, Authentication authentication) {
		forget(request, response);
	}

	// After the account ended its sessions, for the browser that did it: if it was remembered it stays so, under
	// a new key and no longer than before. The old key may be why they did it. Only for changes that end sessions:
	// the new key gets the account's newest session version, which would bring a device back that was just ended.
	@Transactional
	public void replace(AppUser user, HttpServletRequest request, HttpServletResponse response) {
		find(request).filter(login -> login.getUser().getId().equals(user.getId()))
			.filter(login -> clock.instant().isBefore(login.getExpiresAt()))
			// Pressed twice: only the first one finds the old key.
			.filter(login -> logins.deleteByTokenHash(login.getTokenHash()) == 1)
			.ifPresent(login -> remember(login.getUser(), user.getSessionVersion(), login.getExpiresAt(), response));
	}

	// SameSite keeps the cookie out of requests another site makes.
	boolean isCookieIn(HttpServletRequest request) {
		return WebUtils.getCookie(request, cookieName) != null;
	}

	private Optional<RememberedLogin> find(HttpServletRequest request) {
		return keyIn(request).flatMap(key -> logins.findByTokenHash(OneTimeTokens.hash(key)));
	}

	private Optional<String> keyIn(HttpServletRequest request) {
		return Optional.ofNullable(WebUtils.getCookie(request, cookieName))
			.map(Cookie::getValue)
			.filter(OneTimeTokens::isWellFormed);
	}

	private void remember(AppUser user, int sessionVersion, Instant until, HttpServletResponse response) {
		String key = OneTimeTokens.newToken();
		logins.save(new RememberedLogin(user, OneTimeTokens.hash(key), sessionVersion, until));
		setCookie(response, key, Duration.between(clock.instant(), until));
	}

	private void forget(HttpServletRequest request, HttpServletResponse response) {
		keyIn(request).ifPresent(key -> logins.deleteByTokenHash(OneTimeTokens.hash(key)));
		if (isCookieIn(request)) {
			removeCookie(response);
		}
	}

	private void removeCookie(HttpServletResponse response) {
		setCookie(response, "", Duration.ZERO);
	}

	// Lax: sent when someone follows a link from an email, but not with a form another site submits.
	private void setCookie(HttpServletResponse response, String value, Duration maxAge) {
		Cookie cookie = new Cookie(cookieName, value);
		cookie.setPath("/");
		cookie.setHttpOnly(true);
		cookie.setSecure(secure);
		cookie.setAttribute("SameSite", "Lax");
		cookie.setMaxAge((int) maxAge.toSeconds());
		response.addCookie(cookie);
	}
}
