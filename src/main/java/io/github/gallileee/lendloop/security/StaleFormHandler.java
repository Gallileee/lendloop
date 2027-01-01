package io.github.gallileee.lendloop.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.authentication.logout.SecurityContextLogoutHandler;
import org.springframework.security.web.csrf.CsrfException;

// A form whose CSRF token isn't valid any more is refused as before, but the person gets somewhere useful:
// - "Log in" pressed twice: the first press logged in and changed the token, the second one was an error page.
// - The token's cookie is gone (the browser was closed, or the person logged out in another tab).
// - "Log out" in an old tab still logs out if the browser is remembered. That cookie comes only with requests
//   from our own pages (SameSite), so another site can't do this to anyone.
class StaleFormHandler implements AccessDeniedHandler {

	// Forms for people who aren't logged in; each shows the notice for ?expired.
	private static final Set<String> PUBLIC_FORMS = Set.of("/login", "/register", "/forgot-password");

	private final AccessDeniedHandler otherwise = new AccessDeniedHandlerImpl();
	private final SecurityContextLogoutHandler logout = new SecurityContextLogoutHandler();
	private final RememberedLogins rememberedLogins;

	StaleFormHandler(RememberedLogins rememberedLogins) {
		this.rememberedLogins = rememberedLogins;
	}

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
			throws IOException, ServletException {
		if (!(denied instanceof CsrfException)) {
			otherwise.handle(request, response, denied);
			return;
		}
		String path = request.getRequestURI().substring(request.getContextPath().length());
		Authentication who = SecurityContextHolder.getContext().getAuthentication();
		boolean loggedIn = who != null && who.isAuthenticated();
		if (path.equals("/logout") && (!loggedIn || rememberedLogins.isCookieIn(request))) {
			rememberedLogins.logout(request, response, who);
			logout.logout(request, response, who);
			response.sendRedirect(request.getContextPath() + "/login?logout");
			return;
		}
		if (loggedIn) {
			if (path.equals("/login") || path.equals("/register")) {
				response.sendRedirect(request.getContextPath() + "/items");
			}
			else {
				otherwise.handle(request, response, denied);
			}
			return;
		}
		response.sendRedirect(request.getContextPath() + (PUBLIC_FORMS.contains(path) ? path : "/login") + "?expired");
	}
}
