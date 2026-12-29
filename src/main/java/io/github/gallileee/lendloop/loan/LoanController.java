package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.Dates;
import io.github.gallileee.lendloop.web.Messages;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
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
	private final WaitingList waiting;
	private final WaitingTurns turns;
	private final Dates dates;
	private final Messages messages;

	public LoanController(LoanService loanService, WaitingList waiting, WaitingTurns turns, Dates dates, Messages messages) {
		this.loanService = loanService;
		this.waiting = waiting;
		this.turns = turns;
		this.dates = dates;
		this.messages = messages;
	}

	// Sent along with an error about taken days: one press waits for them.
	public record WaitOffer(Long itemId, Long groupId, LocalDate from, LocalDate until) {
	}

	// The reasons that pass by themselves.
	private static final Set<String> WORTH_WAITING = Set.of("loan.rule.someoneHasIt", "loan.rule.reservedNow",
			"loan.rule.daysOut", "loan.rule.daysTaken", "waiting.rule.othersFirst");

	@GetMapping
	String overview(@AuthenticationPrincipal AppUserDetails me, Model model) {
		LoanService.Overview overview = loanService.overview(me.id());
		model.addAttribute("overview", overview);
		model.addAttribute("extensionRanges", loanService.extensionRanges(overview.borrowed()));
		model.addAttribute("today", dates.today());
		model.addAttribute("clashes", loanService.clashes(
				Stream.of(overview.incomingRequests(), overview.extensionRequests(), overview.promised())
					.flatMap(List::stream)
					.toList()));
		model.addAttribute("dueDates", loanService.dueDateRanges(
				overview.incomingRequests().stream().map(l -> l.getItem().getId()).distinct().toList()));
		List<WaitingList.Entry> entries = waiting.entriesOf(me.id());
		model.addAttribute("waiting", entries);
		model.addAttribute("waitingUntold", !entries.isEmpty() && !waiting.canTell(me.id()));
		model.addAttribute("lastDay", dates.today().plusDays(LoanService.MAX_LOAN_DAYS));
		return "loans/list";
	}

	// With from and until: a request for those days.
	@PostMapping
	String request(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) String message, @RequestParam(required = false) Long groupId,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
			RedirectAttributes redirect) {
		return run(redirect, backTo(groupId), "loan.rule.alreadyAsked", () -> {
			try {
				return asked(loanService.request(itemId, me.id(), message, from, until));
			}
			catch (LoanRuleException e) {
				if (WORTH_WAITING.contains(e.getCodes()[0])) {
					redirect.addFlashAttribute("waitOffer", new WaitOffer(itemId, groupId, from, until));
				}
				if (e.getCodes()[0].equals("waiting.rule.othersFirst")) {
					turns.nudge(itemId);
				}
				throw e;
			}
		});
	}

	private String asked(Loan loan) {
		String owner = loan.getItem().getOwner().getDisplayName();
		return loan.isForDays()
				? messages.text("loan.flash.askedForDays", owner, loan.getItem().getName(),
						dates.local(loan.getStartDate(), loan.getDueDate()))
				: messages.text("loan.flash.asked", owner, loan.getItem().getName());
	}

	@PostMapping("/{id}/approve")
	String approve(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", "loan.rule.alreadyLent", () -> {
			Loan loan = loanService.approve(id, me.id(), dueDate);
			return loan.getStatus() == LoanStatus.RESERVED
					? withOthers(loan, messages.text("loan.flash.reserved", loan.getItem().getName(),
							loan.getBorrowerDisplayName(), dates.local(loan.getStartDate(), loan.getDueDate())))
					: lent(loan);
		});
	}

	@PostMapping("/{id}/hand-over")
	String handOver(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", "loan.rule.alreadyLent", () -> lent(loanService.handOver(id, me.id())));
	}

	// By the owner; the borrower uses cancel.
	@PostMapping("/{id}/call-off")
	String callOff(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			Loan loan = loanService.callOff(id, me.id());
			boolean told = loan.getBorrower().mayBeEmailed(EmailList.REQUESTS);
			return messages.text(told ? "loan.flash.calledOff" : "loan.flash.calledOff.notTold", loan.getItem().getName(), loan.getBorrowerDisplayName());
		});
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
			return messages.text(loan.wasReserved() ? "loan.flash.withdrewReservation" : "loan.flash.withdrew",
					loan.getItem().getName());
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
			return withOthers(loan, messages.text("loan.flash.extensionAccepted", loan.getBorrower().getDisplayName(),
					loan.getItem().getName(), dates.local(loan.getDueDate())));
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

	// Without days: for as soon as it is free.
	@PostMapping("/waiting")
	String startWaiting(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) Long groupId,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
			RedirectAttributes redirect) {
		return run(redirect, backTo(groupId), "loan.rule.noSuchItem", () -> {
			String item = waiting.join(itemId, me.id(), from, until).getName();
			return from == null ? messages.text("waiting.flash.added", item)
					: messages.text("waiting.flash.addedDays", item, dates.local(from, until));
		});
	}

	// From a group's page, where the thing is known rather than the entry.
	@PostMapping("/waiting/stop")
	String stopWaitingFor(@AuthenticationPrincipal AppUserDetails me, @RequestParam Long itemId,
			@RequestParam(required = false) Long groupId, RedirectAttributes redirect) {
		return run(redirect, backTo(groupId), null, () -> {
			waiting.leaveForNow(itemId, me.id());
			return messages.text("waiting.flash.stopped");
		});
	}

	@PostMapping("/waiting/{id}/stop")
	String stopWaiting(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id, RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", null, () -> {
			waiting.leave(id, me.id());
			return messages.text("waiting.flash.stopped");
		});
	}

	// For what they waited for, or for the other days that were offered.
	@PostMapping("/waiting/{id}/ask")
	String askInstead(@AuthenticationPrincipal AppUserDetails me, @PathVariable Long id,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate until,
			RedirectAttributes redirect) {
		return run(redirect, "redirect:/loans", "loan.rule.alreadyAsked",
				() -> asked(loanService.requestInstead(id, me.id(), from, until)));
	}

	private static String backTo(Long groupId) {
		return groupId == null ? "redirect:/loans" : "redirect:/groups/" + groupId;
	}

	private String lent(Loan loan) {
		return withOthers(loan, messages.text("loan.flash.lent", loan.getItem().getName(),
				loan.getBorrowerDisplayName(), dates.local(loan.getDueDate())));
	}

	// The owner needn't decline the requests that can't be met any more, and reads that here.
	private String withOthers(Loan loan, String message) {
		return loan.getOthersInLine() == 0 ? message
				: message + " " + messages.text("loan.flash.othersInLine", loan.getOthersInLine());
	}

	// Runs one action and turns its outcome into a flash message. A unique-constraint violation
	// means another request won a race (see LoanService); it's reported with the raceCode text.
	private String run(RedirectAttributes redirect, String back, String raceCode, Supplier<String> action) {
		try {
			redirect.addFlashAttribute("message", action.get());
		}
		catch (LoanRuleException e) {
			redirect.addFlashAttribute("error", messages.text(e.getCodes()[0], Arrays.stream(e.getArguments())
				.map(arg -> arg instanceof LocalDate day ? dates.local(day) : arg)
				.toArray()));
		}
		// The loan was deleted between reading and changing it, with the account of the other person.
		catch (OptimisticLockingFailureException e) {
			redirect.addFlashAttribute("error", messages.text("loan.rule.gone"));
		}
		// Two changes waited for each other, and the database stopped this one.
		catch (PessimisticLockingFailureException e) {
			redirect.addFlashAttribute("error", messages.text("loan.rule.tryAgain"));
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
