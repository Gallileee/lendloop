package io.github.gallileee.lendloop.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;

// Answers uploads over the server's own limit (spring.servlet.multipart.*). Such a request loses all
// its fields, the CSRF token too, so without this filter the CSRF check would refuse it with a bare
// "something went wrong". Files a little over the photo limit don't get here: the form handles them
// and keeps what was typed (ItemController).
//
// Runs before the CSRF check and only ever redirects back to the form with a message.
public class UploadLimitFilter extends OncePerRequestFilter {

	// The addresses the item form posts to: /items (a new one) and /items/{id}.
	private static final Pattern ITEM_FORM = Pattern.compile("/items(?:/(\\d{1,18}))?");

	// The question a new item answers (ItemController.createAnswer), only as the form itself writes it.
	private static final Pattern WANTED = Pattern.compile("wanted=\\d{1,18}");

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String type = request.getContentType();
		return !"POST".equals(request.getMethod()) || type == null || !type.toLowerCase().startsWith("multipart/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		try {
			// Read here once; the CSRF check and the controller get the same parts.
			request.getParts();
		}
		catch (IllegalStateException e) {
			// How the servlet API reports a file or request over the limit.
			refuse(request, response);
			return;
		}
		catch (IOException | ServletException e) {
			// Not a multipart body after all, or it ended early. No browser sends this, so there is no error
			// page, which would fail too: it would read the same body again.
			response.setStatus(HttpServletResponse.SC_BAD_REQUEST);
			return;
		}
		chain.doFilter(request, response);
	}

	private static void refuse(HttpServletRequest request, HttpServletResponse response) throws IOException {
		Matcher form = ITEM_FORM.matcher(request.getRequestURI().substring(request.getContextPath().length()));
		if (!form.matches()) {
			response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
			return;
		}
		String question = request.getQueryString();
		String page = form.group(1) == null ? "/items/new" : "/items/" + form.group(1) + "/edit";
		response.sendRedirect(request.getContextPath() + page + "?photoTooLarge"
				+ (question != null && WANTED.matcher(question).matches() ? "&" + question : ""));
	}
}
