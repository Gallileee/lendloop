package io.github.gallileee.lendloop.web;

import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.security.LoginThrottle;
import java.util.Optional;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@Controller
public class PageController {

	private final LoginThrottle loginThrottle;

	public PageController(LoginThrottle loginThrottle) {
		this.loginThrottle = loginThrottle;
	}

	@GetMapping("/")
	String home() {
		return "redirect:/items";
	}

	@GetMapping("/login")
	String login(@AuthenticationPrincipal AppUserDetails me, @RequestParam Optional<String> expired, Model model) {
		// A stale form of someone whose browser is remembered: by now they are logged in again.
		if (me != null && expired.isPresent()) {
			return "redirect:/items?expired";
		}
		model.addAttribute("lockoutMinutes", loginThrottle.window().toMinutes());
		return "login";
	}
}
