package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.calendar.CalendarService;
import io.github.gallileee.lendloop.loan.LoanReminderTests.Sent;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.LanguageResolver;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// A borrower asks for more time and the owner answers.
class ExtensionTests extends LoanFriends {

	@Autowired
	LoanReminderJob reminders;

	@Autowired
	CalendarService calendars;

	private void ask(LocalDate date, String note) throws Exception {
		send(sam, "/loans/" + loanId + "/extension", "dueDate", date, "message", note)
			.andExpect(flash().attributeExists("message"));
	}

	private void refused(LocalDate date, String because) throws Exception {
		send(sam, "/loans/" + loanId + "/extension", "dueDate", date).andExpect(flash().attribute("error", because));
	}

	private void setDue(LocalDate date) {
		jdbc.update("update loan set due_date = ? where id = ?", date, loanId);
	}

	@Test
	void nothingChangesUntilTheOwnerAccepts() throws Exception {
		LocalDate later = due.plusDays(7);
		ask(later, "We haven't\nfinished <b>it</b>");

		assertThat(loan().getDueDate()).isEqualTo(due);
		assertThat(page(alex, "/loans")).contains("Sam wants to keep Catan until " + dates.format(later))
			.contains("finished &lt;b&gt;it&lt;/b&gt;")
			.contains("1 waiting for your answer");
		assertThat(page(sam, "/loans")).contains("You asked Alex to keep it until " + dates.format(later))
			.doesNotContain("Ask for more time");
		Sent asked = mails(1).get(0);
		assertThat(asked.getTo()).containsExactly("alex@example.com");
		assertThat(asked.getSubject()).isEqualTo("Sam would like to keep “Catan” longer");
		assertThat(asked.getText()).contains("until " + dates.format(later) + ". It is due " + dates.format(due) + " now.")
			.contains("“We haven't finished <b>it</b>”")
			.contains("/unsubscribe");

		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", later)
			.andExpect(flash().attribute("message", "Sam can keep “Catan” until " + dates.format(later) + "."));

		assertThat(loan().getDueDate()).isEqualTo(later);
		assertThat(loan().getOriginalDueDate()).isEqualTo(due);
		Sent answer = mails(1).get(0);
		assertThat(answer.getTo()).containsExactly("sam@example.com");
		assertThat(answer.getSubject()).isEqualTo("You can keep “Catan” until " + dates.format(later));
		assertThat(page(sam, "/loans")).contains("moved from " + dates.format(due)).contains("Ask for more time");
		assertThat(page(alex, "/loans")).doesNotContain("waiting for your answer");
	}

	@Test
	void aDeclineKeepsTheDateAndTheBorrowerCanAskAgain() throws Exception {
		ask(due.plusDays(7), "Please");
		mails(1);
		send(alex, "/loans/" + loanId + "/extension/decline", "dueDate", due.plusDays(7))
			.andExpect(flash().attributeExists("message"));

		assertThat(loan().getDueDate()).isEqualTo(due);
		assertThat(loan().getOriginalDueDate()).isNull();
		assertThat(loan().getExtensionNote()).isNull();
		assertThat(mails(1).get(0).getText()).contains("The return date is still " + dates.format(due));
		assertThat(page(sam, "/loans")).contains("Alex declined your request to keep it until " + dates.format(due.plusDays(7)));

		ask(due.plusDays(2), "");
		assertThat(loan().getExtensionDueDate()).isEqualTo(due.plusDays(2));
	}

	@Test
	void theDateMustBeLaterThanTheDueDateAndTodayAndWithinAYear() throws Exception {
		String because = "Pick a day after the current return date and after today, at most a year from now.";
		refused(due, because);
		refused(due.minusDays(1), because);
		refused(dates.today().plusDays(LoanService.MAX_LOAN_DAYS + 1), because);
		send(sam, "/loans/" + loanId + "/extension").andExpect(flash().attribute("error", because));
		setDue(dates.today().minusDays(3));
		refused(dates.today(), because);
		refused(dates.today().minusDays(1), because);
		assertThat(loan().getExtensionStatus()).isNull();
		noMail();
		ask(dates.today().plusDays(1), "");
	}

	@Test
	void aLoanDueAYearFromNowOffersNoForm() throws Exception {
		setDue(dates.today().plusDays(LoanService.MAX_LOAN_DAYS));
		assertThat(page(sam, "/loans")).contains("Catan").doesNotContain("Ask for more time");
	}

	@Test
	void thereIsOneOpenRequestPerLoanUntilItIsWithdrawn() throws Exception {
		ask(due.plusDays(7), "");
		refused(due.plusDays(8), "You've already asked for more time. Withdraw that request to propose another date.");
		send(sam, "/loans/" + loanId + "/extension/withdraw").andExpect(flash().attributeExists("message"));
		assertThat(page(alex, "/loans")).doesNotContain("Sam wants to keep");
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", due.plusDays(7))
			.andExpect(flash().attribute("error", "That request for more time was already answered or withdrawn."));
		ask(due.plusDays(8), "");
		assertThat(loan().getExtensionDueDate()).isEqualTo(due.plusDays(8));
	}

	// The email is written after the commit, when the borrower may already have changed their mind.
	@Test
	void anEmailAboutARequestTakenBackMeanwhileIsNotCurrent() throws Exception {
		ask(due.plusDays(7), "");
		assertThat(RequestEvent.Kind.EXTENSION_ASKED.isCurrent(loan())).isTrue();
		send(sam, "/loans/" + loanId + "/extension/withdraw");
		assertThat(RequestEvent.Kind.EXTENSION_ASKED.isCurrent(loan())).isFalse();
		assertThat(RequestEvent.Kind.EXTENSION_DECLINED.isCurrent(loan())).isFalse();
	}

	@Test
	void theOwnerAnswersTheDateTheySaw() throws Exception {
		ask(due.plusDays(30), "");
		String because = "The proposed date has changed since you opened the page. Look at the new one and answer again.";
		for (String answer : new String[] {"accept", "decline"}) {
			send(alex, "/loans/" + loanId + "/extension/" + answer, "dueDate", due.plusDays(7))
				.andExpect(flash().attribute("error", because));
			send(alex, "/loans/" + loanId + "/extension/" + answer).andExpect(flash().attribute("error", because));
		}
		assertThat(loan().isExtensionOpen()).isTrue();
		assertThat(loan().getDueDate()).isEqualTo(due);
	}

	@Test
	void onlyTheBorrowerAsksAndOnlyTheOwnerAnswers() throws Exception {
		send(kim, "/loans/" + loanId + "/extension", "dueDate", due.plusDays(1)).andExpect(status().isNotFound());
		send(alex, "/loans/" + loanId + "/extension", "dueDate", due.plusDays(1)).andExpect(status().isNotFound());
		ask(due.plusDays(1), "");
		for (String answer : new String[] {"accept", "decline"}) {
			send(sam, "/loans/" + loanId + "/extension/" + answer, "dueDate", due.plusDays(1)).andExpect(status().isNotFound());
			send(kim, "/loans/" + loanId + "/extension/" + answer, "dueDate", due.plusDays(1)).andExpect(status().isNotFound());
		}
		send(alex, "/loans/" + loanId + "/extension/withdraw").andExpect(status().isNotFound());
		assertThat(loan().isExtensionOpen()).isTrue();
	}

	@Test
	void aReturnDropsTheRequest() throws Exception {
		ask(due.plusDays(7), "Private reasons");
		mails(1);
		send(alex, "/loans/" + loanId + "/return").andExpect(flash().attributeExists("message"));

		assertThat(loan().getExtensionStatus()).isNull();
		assertThat(loan().getExtensionNote()).isNull();
		assertThat(page(alex, "/loans")).doesNotContain("wants to keep").doesNotContain("waiting for your answer");
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", due.plusDays(7))
			.andExpect(flash().attribute("error", "This was already marked as returned."));
		refused(due.plusDays(8), "This was already marked as returned.");
		assertThat(loan().getStatus()).isEqualTo(LoanStatus.RETURNED);
		noMail();
	}

	@Test
	void aProposedDateThatHasPassedCanOnlyBeDeclined() throws Exception {
		ask(due.plusDays(1), "");
		LocalDate yesterday = dates.today().minusDays(1);
		jdbc.update("update loan set due_date = ?, extension_due_date = ? where id = ?", yesterday.minusDays(1), yesterday,
				loanId);
		assertThat(page(alex, "/loans")).contains("That date has passed").doesNotContain("extension/accept");
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", yesterday)
			.andExpect(flash().attribute("error", "That date has already passed. Decline it, and they can ask for a later one."));
		send(alex, "/loans/" + loanId + "/extension/decline", "dueDate", yesterday)
			.andExpect(flash().attributeExists("message"));
	}

	@Test
	void remindersFollowTheAcceptedDate() throws Exception {
		LocalDate today = dates.today();
		setDue(today.minusDays(2));
		assertThat(reminders.sendReminders(today)).as("overdue: borrower and owner").isEqualTo(2);
		mails(2);
		LocalDate later = today.plusDays(4);
		ask(later, "");
		assertThat(reminders.sendReminders(today.plusDays(7))).as("an open request changes nothing").isEqualTo(1);
		jdbc.update("update loan set last_reminder_on = ? where id = ?", today, loanId);
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", later);
		mails(3);

		assertThat(reminders.sendReminders(today.plusDays(1))).isZero();
		assertThat(reminders.sendReminders(later.minusDays(1))).isEqualTo(1);
		assertThat(mails(1).get(0).getText()).contains(dates.format(later));
		assertThat(reminders.sendReminders(later.plusDays(1))).as("late again: both hear").isEqualTo(2);
	}

	@Test
	void theCalendarFollowsTheAcceptedDate() throws Exception {
		calendars.makeLink(sam.getId());
		String token = calendars.linkOf(sam.getId()).orElseThrow().replaceAll(".*/|\\.ics$", "");
		String before = due.toString().replace("-", "");
		String after = due.plusDays(7).toString().replace("-", "");
		ask(due.plusDays(7), "");
		assertThat(calendars.calendarFor(token).orElseThrow()).contains("DTSTART;VALUE=DATE:" + before);
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", due.plusDays(7));
		assertThat(calendars.calendarFor(token).orElseThrow()).contains("DTSTART;VALUE=DATE:" + after)
			.doesNotContain("DTSTART;VALUE=DATE:" + before);
	}

	@Test
	void theHistoryKeepsTheFirstDateAndNothingElse() throws Exception {
		for (int days : new int[] {7, 9}) {
			ask(due.plusDays(days), "Private reasons");
			send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", due.plusDays(days));
		}
		send(alex, "/loans/" + loanId + "/return");
		assertThat(page(alex, "/items/" + catan.getId() + "/history"))
			.contains("Return date moved from " + dates.format(due) + " to " + dates.format(due.plusDays(9)))
			.contains("Returned on time")
			.doesNotContain("Private reasons");
	}

	@Test
	void emailsRespectTheSettingAndTheLanguage() throws Exception {
		change(alex, user -> user.turnOff(EmailList.REQUESTS));
		change(sam, user -> user.changeLanguage(LanguageResolver.CZECH));
		ask(due.plusDays(7), "");
		noMail();
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", due.plusDays(7));
		assertThat(mails(1).get(0).getSubject()).startsWith("Prodlouženo do ").endsWith(": „Catan“");
		change(sam, user -> user.turnOff(EmailList.REQUESTS));
		ask(due.plusDays(8), "");
		send(alex, "/loans/" + loanId + "/extension/decline", "dueDate", due.plusDays(8));
		noMail();
	}

	@Test
	void anAccountCanBeDeletedAfterAnExtendedLoanIsBack() throws Exception {
		ask(due.plusDays(7), "Private reasons");
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", due.plusDays(7));
		ask(due.plusDays(9), "Private reasons");
		send(alex, "/loans/" + loanId + "/return");
		send(sam, "/settings/delete", "currentPassword", "secret").andExpect(status().is3xxRedirection());
		assertThat(users.existsById(sam.getId())).isFalse();
		assertThat(loan().isBorrowerDeleted()).isTrue();
		assertThat(page(alex, "/items/" + catan.getId() + "/history")).contains("Deleted account");
	}
}
