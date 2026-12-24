package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.web.Dates;
import io.github.gallileee.lendloop.web.Messages;
import java.time.LocalDate;
import java.util.function.Supplier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

// Every action redirects back to the loans page (or the group it came from) with a message,
// so a reload never repeats it.
@Controller
@RequestMapping("/loans")
public class LoanController {

	private final LoanService loanService;
	private final ReturnWatches watches;
	private final Dates dates;
	private final Messages messages;

	public LoanController(LoanService loanService, ReturnWatches watches, Dates dates, Messages messages) {
		this.loanService = loanService;
		this.watches = watches;
		this.dates = dates;
		this.messages = messages;
	}

	@GetMapping
	String overview(@AuthenticationPrincipal AppUserDetails me, Model model) {
		LoanService.Overview overview = loanService.overview(me.id());
		model.addAttribute("overview", overview);
		model.addAttribute("extensionRanges", loanService.extensionRanges(overview.borrowed()));
		model.addAttribute("today", dates.today());
		model.addAttribute("dueDates", loanService.dueDateRange());
		return "loans/list";
	}

	@PostMapping
	String request(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) String message, @RequestParam(required = false) Long groupId,
			RedirectAttributes redirect) {
		return run(redirect, backTo(groupId), "loan.rule.alreadyAsked", () -> {
			Loan loan = loanService.request(itemId, me.id(), message);
			return messages.text("loan.flash.asked", loan.getItem().getOwner().getDisplayName(), loan.getItem().getName());
		});
	}

	@PostMapping("/{id}/approve")
	String approve(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", "loan.rule.alreadyLent", () -> lent(loanService.approve(id, me.id(), dueDate)));
	}

	// From the My things page: the owner lends an item to someone who isn't on Lendloop.
	@PostMapping("/outside")
	String lendToOutsider(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) String borrowerName,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/items", "loan.rule.alreadyLent",
				() -> lent(loanService.lendToOutsider(itemId, me.id(), borrowerName, dueDate)));
	}

	@PostMapping("/{id}/decline")
	String decline(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.decline(id, me.id());
			return messages.text("loan.flash.declined", loan.getBorrower().getDisplayName());
		});
	}

	@PostMapping("/{id}/cancel")
	String cancel(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.cancel(id, me.id());
			return messages.text("loan.flash.withdrew", loan.getItem().getName());
		});
	}

	@PostMapping("/{id}/return")
	String markReturned(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.markReturned(id, me.id());
			return messages.text("loan.flash.returned", loan.getItem().getName());
		});
	}

	// The borrower asks for more time; the owner answers.
	@PostMapping("/{id}/extension")
	String askForExtension(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
			@RequestParam(required = false) String message, RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.askForExtension(id, me.id(), dueDate, message);
			return messages.text("loan.flash.extensionAsked", loan.getItem().getOwner().getDisplayName(),
					loan.getItem().getName(), dates.local(loan.getExtensionDueDate()));
		});
	}

	@PostMapping("/{id}/extension/withdraw")
	String withdrawExtension(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.withdrawExtension(id, me.id());
			return messages.text("loan.flash.extensionWithdrawn", loan.getItem().getName(),
					dates.local(loan.getDueDate()));
		});
	}

	// dueDate is the proposed date the owner saw, not one they choose.
	@PostMapping("/{id}/extension/accept")
	String acceptExtension(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.acceptExtension(id, me.id(), dueDate);
			return messages.text("loan.flash.extensionAccepted", loan.getBorrower().getDisplayName(),
					loan.getItem().getName(), dates.local(loan.getDueDate()));
		});
	}

	@PostMapping("/{id}/extension/decline")
	String declineExtension(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.declineExtension(id, me.id(), dueDate);
			return messages.text("loan.flash.extensionDeclined", loan.getItem().getName(),
					dates.local(loan.getDueDate()));
		});
	}

	// "Tell me when it's back", from a group's page.
	@PostMapping("/watch")
	String watch(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) Long groupId, RedirectAttributes redirect) {
		return run(redirect, backTo(groupId), "loan.rule.noSuchItem",
				() -> messages.text("watch.flash.added", watches.watch(itemId, me.id()).getName()));
	}

	@PostMapping("/watch/stop")
	String stopWatching(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) Long groupId, RedirectAttributes redirect) {
		return run(redirect, backTo(groupId), null, () -> {
			watches.stop(itemId, me.id());
			return messages.text("watch.flash.stopped");
		});
	}

	private static String backTo(Long groupId) {
		return groupId == null ? "redirect:/loans" : "redirect:/groups/" + groupId;
	}

	private String lent(Loan loan) {
		return messages.text("loan.flash.lent", loan.getItem().getName(), loan.getBorrowerDisplayName(),
				dates.local(loan.getDueDate()));
	}

	// Runs one action and turns its outcome into a flash message. A unique-constraint violation
	// means another request won a race (see LoanService); it's reported with the raceCode text.
	private String run(RedirectAttributes redirect, String back, String raceCode, Supplier<String> action) {
		try {
			redirect.addFlashAttribute("message", action.get());
		}
		catch (LoanRuleException e) {
			redirect.addFlashAttribute("error", messages.text(e));
		}
		// The loan was deleted between reading and changing it, with the account of the other person.
		catch (OptimisticLockingFailureException e) {
			redirect.addFlashAttribute("error", messages.text("loan.rule.gone"));
		}
		catch (DataIntegrityViolationException e) {
			if (raceCode == null) {
				throw e;
			}
			redirect.addFlashAttribute("error", messages.text(raceCode));
		}
		return back;
	}
}
