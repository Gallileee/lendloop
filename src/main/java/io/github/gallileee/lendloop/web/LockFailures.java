package io.github.gallileee.lendloop.web;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

// Two changes waited for each other and the database stopped one of them. Nothing was changed, so the page
// says to try again instead of showing an error. The lock order (LoanService) should prevent it.
@ControllerAdvice
class LockFailures {

	private final Messages messages;

	LockFailures(Messages messages) {
		this.messages = messages;
	}

	@ExceptionHandler(PessimisticLockingFailureException.class)
	String tryAgain(HttpServletRequest request, RedirectAttributes redirect) {
		redirect.addFlashAttribute("error", messages.text("loan.rule.tryAgain"));
		String path = request.getRequestURI().substring(request.getContextPath().length());
		return path.startsWith("/groups") ? "redirect:/groups" : path.startsWith("/items") ? "redirect:/items" : "redirect:/loans";
	}
}
