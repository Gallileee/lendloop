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
import org.springframework.security.web.csrf.CsrfException;

// A form whose CSRF token isn't valid any more is refused as before, but the person gets somewhere useful:
// - "Log in" pressed twice: the first press logged in and changed the token, the second one was an error page.
// - Sessions live in memory, so after a restart (a sleeping free host wakes up) every open form is stale.
class StaleFormHandler implements AccessDeniedHandler {

	// Forms for people who aren't logged in; each shows the notice for ?expired.
	private static final Set<String> PUBLIC_FORMS = Set.of("/login", "/register", "/forgot-password");

	private final AccessDeniedHandler otherwise = new AccessDeniedHandlerImpl();

	@Override
	public void handle(HttpServletRequest request, HttpServletResponse response, AccessDeniedException denied)
			throws IOException, ServletException {
		if (!(denied instanceof CsrfException)) {
			otherwise.handle(request, response, denied);
			return;
		}
		String path = request.getRequestURI().substring(request.getContextPath().length());
		Authentication who = SecurityContextHolder.getContext().getAuthentication();
		if (who != null && who.isAuthenticated()) {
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
