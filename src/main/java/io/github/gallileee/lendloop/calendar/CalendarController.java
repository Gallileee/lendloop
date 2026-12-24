package io.github.gallileee.lendloop.calendar;

import io.github.gallileee.lendloop.security.AppUserDetails;
import java.nio.charset.StandardCharsets;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
class CalendarController {

	private static final MediaType ICS = new MediaType("text", "calendar", StandardCharsets.UTF_8);

	private final CalendarService calendars;

	CalendarController(CalendarService calendars) {
		this.calendars = calendars;
	}

	// Works without a login (SecurityConfig); a wrong or replaced link is a plain 404.
	@GetMapping("/calendar/{token}.ics")
	ResponseEntity<String> calendar(@PathVariable String token) {
		return calendars.calendarFor(token)
			.map(calendar -> ResponseEntity.ok().contentType(ICS).header("X-Robots-Tag", "noindex").body(calendar))
			.orElseGet(() -> ResponseEntity.notFound().build());
	}

	@PostMapping("/settings/calendar")
	String makeLink(@AuthenticationPrincipal AppUserDetails me, RedirectAttributes redirect) {
		calendars.makeLink(me.id());
		redirect.addFlashAttribute("calendar", "MADE");
		return "redirect:/settings#calendar";
	}

	@PostMapping("/settings/calendar/off")
	String turnOff(@AuthenticationPrincipal AppUserDetails me, RedirectAttributes redirect) {
		calendars.turnOff(me.id());
		redirect.addFlashAttribute("calendar", "OFF");
		return "redirect:/settings#calendar";
	}
}
