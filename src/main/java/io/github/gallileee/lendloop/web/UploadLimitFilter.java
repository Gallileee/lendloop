package io.github.gallileee.lendloop.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.web.filter.OncePerRequestFilter;

// Answers uploads over the server's own limit (spring.servlet.multipart.*). Such a request loses all
// its fields, the CSRF token too, so without this filter the CSRF check would refuse it with a bare
// "something went wrong". Files a little over the photo limit don't get here: the form handles them
// and keeps what was typed (ItemController).
//
// It also lets only a few uploads in at a time and has the others wait. On a host with 512 MB, two
// dozen people sending photos at the same moment would otherwise use up the container's memory.
//
// Runs before the CSRF check and only ever redirects back to the form with a message.
public class UploadLimitFilter extends OncePerRequestFilter {

	// The addresses the item form posts to: /items (a new one) and /items/{id}.
	private static final Pattern ITEM_FORM = Pattern.compile("/items(?:/(\\d{1,18}))?");

	private static final int MAX_UPLOADS = 3;

	private final Semaphore uploads;
	private final Duration maxWait;

	public UploadLimitFilter() {
		this(MAX_UPLOADS, Duration.ofSeconds(20));
	}

	UploadLimitFilter(int maxUploads, Duration maxWait) {
		this.uploads = new Semaphore(maxUploads, true);
		this.maxWait = maxWait;
	}

	@Override
	protected boolean shouldNotFilter(HttpServletRequest request) {
		String type = request.getContentType();
		return !"POST".equals(request.getMethod()) || type == null || !type.toLowerCase().startsWith("multipart/");
	}

	@Override
	protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
			throws ServletException, IOException {
		if (!startUpload()) {
			backToForm(request, response, "photoBusy", HttpServletResponse.SC_SERVICE_UNAVAILABLE);
			return;
		}
		try {
			if (isWithinLimits(request)) {
				chain.doFilter(request, response);
			}
			else {
				backToForm(request, response, "photoTooLarge", HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
			}
		}
		finally {
			uploads.release();
		}
	}

	private boolean startUpload() {
		try {
			return uploads.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS);
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	private static boolean isWithinLimits(HttpServletRequest request) throws ServletException, IOException {
		try {
			// Read here once; the CSRF check and the controller get the same parts.
			request.getParts();
			return true;
		}
		catch (IllegalStateException e) {
			// How the servlet API reports a file or request over the limit.
			return false;
		}
	}

	private static void backToForm(HttpServletRequest request, HttpServletResponse response, String problem,
			int otherwise) throws IOException {
		Matcher form = ITEM_FORM.matcher(request.getRequestURI().substring(request.getContextPath().length()));
		if (!form.matches()) {
			response.sendError(otherwise);
			return;
		}
		String page = form.group(1) == null ? "/items/new" : "/items/" + form.group(1) + "/edit";
		response.sendRedirect(request.getContextPath() + page + "?" + problem);
	}
}
