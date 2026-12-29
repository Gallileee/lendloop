package io.github.gallileee.lendloop.web;

import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.WaitingList;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.security.UnconfirmedAccountCleanup;
import io.github.gallileee.lendloop.user.AppUserRepository;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.regex.Pattern;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;

// Data for the top bar on every page: which section is open (Thymeleaf 3.1 no longer exposes
// the request to templates), how many borrow requests wait for the user's answer, and whether
// to ask the user to confirm their email (with the deletion date once the account has been warned).
// Also whether the user wants book covers.
@ControllerAdvice
public class NavigationAdvice {

	private static final Pattern PHOTO = Pattern.compile("/items/[^/]+/(photo|thumbnail)/");

	private final LoanService loanService;
	private final AppUserRepository users;
	private final UnconfirmedAccountCleanup cleanup;
	private final WaitingList waiting;

	public NavigationAdvice(LoanService loanService, AppUserRepository users, UnconfirmedAccountCleanup cleanup,
			WaitingList waiting) {
		this.loanService = loanService;
		this.users = users;
		this.cleanup = cleanup;
		this.waiting = waiting;
	}

	@ModelAttribute("section")
	String section(HttpServletRequest request) {
		String path = request.getRequestURI().substring(request.getContextPath().length());
		if (path.startsWith("/items")) {
			return "items";
		}
		if (path.startsWith("/groups") || path.startsWith("/join")) {
			return "groups";
		}
		if (path.startsWith("/loans")) {
			return "loans";
		}
		if (path.startsWith("/settings")) {
			return "settings";
		}
		return "";
	}

	// Requests to answer, and things it is their turn to ask for. Two count queries per page view (isPage).
	@ModelAttribute("openRequests")
	long openRequests(@AuthenticationPrincipal AppUserDetails me, HttpServletRequest request) {
		if (me == null || !isPage(request)) {
			return 0;
		}
		return loanService.openRequestsFor(me.id()) + waiting.turnsOf(me.id());
	}

	// Read from the database, not the session: the link may have been opened in another browser.
	@ModelAttribute("emailUnconfirmed")
	boolean emailUnconfirmed(@AuthenticationPrincipal AppUserDetails me, HttpServletRequest request) {
		return me != null && isPage(request) && users.existsByIdAndEmailVerifiedAtIsNull(me.id());
	}

	// Set only for an account that was warned and would still be deleted (unconfirmed, unused).
	@ModelAttribute("deletionDate")
	LocalDate deletionDate(@AuthenticationPrincipal AppUserDetails me, HttpServletRequest request) {
		if (me == null || !isPage(request)) {
			return null;
		}
		return cleanup.deletionDateOf(me.id()).orElse(null);
	}

	// Book covers are opt-in (Settings), so nobody's IP address goes to Open Library unasked.
	// Only the two pages that list items need it.
	@ModelAttribute("showCovers")
	boolean showCovers(@AuthenticationPrincipal AppUserDetails me, HttpServletRequest request) {
		String section = section(request);
		return me != null && isPage(request)
				&& (section.equals("items") || section.equals("groups"))
				&& users.existsByIdAndShowBookCoversTrue(me.id());
	}

	// Not for POSTs, which only redirect, and not for photos: a page can have dozens of them, and each
	// would run all these queries for nothing.
	private static boolean isPage(HttpServletRequest request) {
		return "GET".equals(request.getMethod()) && !PHOTO.matcher(request.getRequestURI()).find();
	}
}
