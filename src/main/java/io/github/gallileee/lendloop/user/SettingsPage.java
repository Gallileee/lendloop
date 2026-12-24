package io.github.gallileee.lendloop.user;

import io.github.gallileee.lendloop.calendar.CalendarService;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.security.ChangeEmailForm;
import io.github.gallileee.lendloop.security.ChangePasswordForm;
import io.github.gallileee.lendloop.security.DeleteAccountForm;
import io.github.gallileee.lendloop.security.EmailChangeService;
import org.springframework.stereotype.Component;
import org.springframework.ui.Model;

// What the Settings page needs besides the form that was just posted. Several controllers render
// the page (settings, password, email change), each after a failed post of its own form, so each
// fills in the others here and keeps its own, with its errors.
@Component
public class SettingsPage {

	private final SettingsService settingsService;
	private final EmailChangeService emailChanges;
	private final AccountDeletionService accountDeletion;
	private final CalendarService calendars;

	public SettingsPage(SettingsService settingsService, EmailChangeService emailChanges,
			AccountDeletionService accountDeletion, CalendarService calendars) {
		this.settingsService = settingsService;
		this.emailChanges = emailChanges;
		this.accountDeletion = accountDeletion;
		this.calendars = calendars;
	}

	public void prepare(Long userId, Model model) {
		if (!model.containsAttribute("form")) {
			model.addAttribute("form", settingsService.formFor(userId));
		}
		if (!model.containsAttribute("passwordForm")) {
			model.addAttribute("passwordForm", new ChangePasswordForm());
		}
		if (!model.containsAttribute("emailForm")) {
			model.addAttribute("emailForm", new ChangeEmailForm());
		}
		if (!model.containsAttribute("deleteForm")) {
			model.addAttribute("deleteForm", new DeleteAccountForm());
		}
		model.addAttribute("deletionBlockers", accountDeletion.blockers(userId));
		model.addAttribute("calendarLink", calendars.linkOf(userId).orElse(null));
		model.addAttribute("pendingEmail", emailChanges.pendingFor(userId).orElse(null));
	}
}
