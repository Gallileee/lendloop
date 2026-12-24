package io.github.gallileee.lendloop.wanted;

import io.github.gallileee.lendloop.group.GroupNotFoundException;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.web.Messages;
import io.github.gallileee.lendloop.web.RuleException;
import jakarta.validation.Valid;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

// Asking a group and closing a question. The group page shows them (GroupController), and answering
// is the ordinary new-item form (ItemController).
@Controller
@RequestMapping("/groups/{groupId}/wanted")
class WantedController {

	private final WantedItems wantedItems;
	private final Messages messages;

	WantedController(WantedItems wantedItems, Messages messages) {
		this.wantedItems = wantedItems;
		this.messages = messages;
	}

	@PostMapping
	String ask(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long groupId,
			@Valid @ModelAttribute("wantedForm") WantedForm form, BindingResult result, RedirectAttributes redirect) {
		// Before anything about the form, so an outsider gets a 404 whatever they send.
		wantedItems.board(groupId, me.id());
		FieldError mistake = result.getFieldError();
		try {
			if (mistake != null) {
				return askAgain(groupId, form, mistake.isBindingFailure()
						? messages.text("wanted.rule.date", WantedItems.MAX_DAYS) : mistake.getDefaultMessage(), redirect);
			}
			wantedItems.ask(groupId, me.id(), form);
		}
		catch (RuleException e) {
			return askAgain(groupId, form, messages.text(e), redirect);
		}
		catch (DataIntegrityViolationException e) {
			// Removed from the group at this very moment (V26).
			throw new GroupNotFoundException(groupId);
		}
		redirect.addFlashAttribute("message", messages.text("wanted.flash.asked", form.getTitle()));
		return "redirect:/groups/" + groupId;
	}

	// The form sits on the group page, so what was typed goes back there with the error.
	private static String askAgain(Long groupId, WantedForm form, String error, RedirectAttributes redirect) {
		redirect.addFlashAttribute("wantedForm", form);
		redirect.addFlashAttribute("wantedError", error);
		return "redirect:/groups/" + groupId + "#wanted";
	}

	@PostMapping("/{id}/close")
	String close(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long groupId, @PathVariable Long id,
			@RequestParam(defaultValue = "false") boolean found, RedirectAttributes redirect) {
		boolean closed = wantedItems.close(groupId, id, me.id());
		redirect.addFlashAttribute("message", messages
			.text(!closed ? "wanted.flash.gone" : found ? "wanted.flash.found" : "wanted.flash.takenBack"));
		return "redirect:/groups/" + groupId;
	}
}
