package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.user.AppUser;
import java.time.Instant;
import java.time.LocalDate;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

// The status rules on their own, without Spring or a database.
class LoanTest {

	private static final Instant NOW = Instant.parse("2026-11-03T12:00:00Z");
	private static final LocalDate TODAY = LocalDate.parse("2026-11-03");

	private static Loan newRequest() {
		AppUser owner = new AppUser("alex@example.com", "Alex", "{noop}x");
		AppUser borrower = new AppUser("sam@example.com", "Sam", "{noop}x");
		return new Loan(new Item(owner, "Catan", null, Category.GAME, true), borrower, "For Friday", NOW);
	}

	// Brings a fresh request into the given status by the normal path.
	private static Loan loanIn(LoanStatus status) {
		Loan loan = status == LoanStatus.RESERVED || status == LoanStatus.EXPIRED
				? new Loan(newRequest().getItem(), newRequest().getBorrower(), null, TODAY.plusDays(10), TODAY.plusDays(12), NOW)
				: newRequest();
		switch (status) {
			case RESERVED -> loan.reserve(NOW);
			case EXPIRED -> loan.expire(NOW);
			case REQUESTED -> { }
			case ACTIVE -> loan.approve(TODAY.plusDays(14), NOW);
			case RETURNED -> {
				loan.approve(TODAY.plusDays(14), NOW);
				loan.markReturned(NOW);
			}
			case DECLINED -> loan.decline(NOW);
			case CANCELLED -> loan.cancel(NOW);
			case LAPSED -> loan.lapse(NOW);
			case TAKEN -> loan.markTaken(NOW);
		}
		return loan;
	}

	@Test
	void aNewLoanIsARequest() {
		Loan loan = newRequest();
		assertThat(loan.getStatus()).isEqualTo(LoanStatus.REQUESTED);
		assertThat(loan.getRequestedAt()).isEqualTo(NOW);
		assertThat(loan.getMessage()).isEqualTo("For Friday");
	}

	@Test
	void theHappyPathIsRequestApproveReturn() {
		Loan loan = newRequest();
		loan.approve(TODAY.plusDays(14), NOW);
		assertThat(loan.getStatus()).isEqualTo(LoanStatus.ACTIVE);
		assertThat(loan.getDueDate()).isEqualTo(TODAY.plusDays(14));
		assertThat(loan.getDecidedAt()).isEqualTo(NOW);

		loan.markReturned(NOW.plusSeconds(60));
		assertThat(loan.getStatus()).isEqualTo(LoanStatus.RETURNED);
		assertThat(loan.getReturnedAt()).isEqualTo(NOW.plusSeconds(60));
	}

	@Test
	void aRequestCanBeDeclinedOrWithdrawn() {
		Loan declined = newRequest();
		declined.decline(NOW);
		assertThat(declined.getStatus()).isEqualTo(LoanStatus.DECLINED);

		Loan cancelled = newRequest();
		cancelled.cancel(NOW);
		assertThat(cancelled.getStatus()).isEqualTo(LoanStatus.CANCELLED);
	}

	@Test
	void aLapsedRequestIsClosedForGood() {
		Loan loan = newRequest();
		loan.lapse(NOW.plusSeconds(60));
		assertThat(loan.getStatus()).isEqualTo(LoanStatus.LAPSED);
		assertThat(loan.getStatus().isOpen()).isFalse();
		assertThat(loan.getDecidedAt()).isEqualTo(NOW.plusSeconds(60));
		// A lapsed request can't be lapsed again or answered afterwards.
		assertRefused(LoanStatus.LAPSED, l -> l.lapse(NOW));
	}

	// Every status except REQUESTED refuses approve and decline.
	@ParameterizedTest
	@EnumSource(value = LoanStatus.class, names = "REQUESTED", mode = EnumSource.Mode.EXCLUDE)
	void onlyARequestCanBeAnswered(LoanStatus status) {
		assertRefused(status, l -> l.approve(TODAY.plusDays(7), NOW));
		assertRefused(status, l -> l.decline(NOW));
		assertRefused(status, l -> l.reserve(NOW));
	}

	// Until the thing changes hands, either can be called off, close with the group or pass by.
	@ParameterizedTest
	@EnumSource(value = LoanStatus.class, names = {"REQUESTED", "RESERVED"}, mode = EnumSource.Mode.EXCLUDE)
	void onlyARequestOrAReservationCanEndWithoutALoan(LoanStatus status) {
		assertRefused(status, l -> l.cancel(NOW));
		assertRefused(status, l -> l.lapse(NOW));
		assertRefused(status, l -> l.expire(NOW));
	}

	@ParameterizedTest
	@EnumSource(value = LoanStatus.class, names = "RESERVED", mode = EnumSource.Mode.EXCLUDE)
	void onlyAReservationCanBeHandedOverOrCalledOff(LoanStatus status) {
		assertRefused(status, l -> l.handOver(NOW));
		assertRefused(status, l -> l.callOff(NOW));
	}

	// The days are 10 to 12 days from now.
	@Test
	void aReservationTakesItsDaysAndALoanEverythingUntilItIsBack() {
		LocalDate day = TODAY.plusDays(10);
		Loan reserved = loanIn(LoanStatus.RESERVED);
		assertThat(reserved.takes(day.minusDays(5), day.minusDays(1), TODAY)).isFalse();
		assertThat(reserved.takes(day.minusDays(5), day, TODAY)).isTrue();
		assertThat(reserved.takes(day.plusDays(1), day.plusDays(1), TODAY)).isTrue();
		assertThat(reserved.takes(day.plusDays(2), day.plusDays(9), TODAY)).isTrue();
		assertThat(reserved.takes(day.plusDays(3), day.plusDays(9), TODAY)).isFalse();

		Loan active = loanIn(LoanStatus.ACTIVE); // due in 14 days
		assertThat(active.takes(TODAY.plusDays(14), TODAY.plusDays(20), TODAY)).isTrue();
		assertThat(active.takes(TODAY.plusDays(15), TODAY.plusDays(20), TODAY)).isFalse();
		LocalDate late = TODAY.plusDays(30);
		assertThat(active.takes(late, late, late)).as("overdue").isTrue();
		assertThat(active.takes(late.plusDays(1), late.plusDays(1), late)).isFalse();
		assertThat(loanIn(LoanStatus.REQUESTED).takes(TODAY, TODAY.plusYears(1), TODAY)).isFalse();
	}

	// Every status except ACTIVE refuses "returned".
	@ParameterizedTest
	@EnumSource(value = LoanStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
	void onlyALentOutItemCanBeReturned(LoanStatus status) {
		assertRefused(status, l -> l.markReturned(NOW));
	}

	@Test
	void overdueMeansActiveAndPastTheDueDate() {
		Loan loan = loanIn(LoanStatus.ACTIVE); // due in 14 days
		assertThat(loan.isOverdueOn(TODAY.plusDays(14))).isFalse();
		assertThat(loan.isOverdueOn(TODAY.plusDays(15))).isTrue();

		loan.markReturned(NOW);
		assertThat(loan.isOverdueOn(TODAY.plusDays(15))).isFalse();
		assertThat(loanIn(LoanStatus.REQUESTED).isOverdueOn(TODAY.plusYears(1))).isFalse();
	}

	@Test
	void onlyRequestsReservationsAndActiveLoansAreOpen() {
		assertThat(LoanStatus.values()).filteredOn(LoanStatus::isOpen)
			.containsExactlyInAnyOrder(LoanStatus.REQUESTED, LoanStatus.RESERVED, LoanStatus.ACTIVE);
	}

	@Test
	void theDayBeforeTheDueDateGetsADueTomorrowReminder() {
		Loan loan = loanIn(LoanStatus.ACTIVE); // due in 14 days
		LocalDate due = TODAY.plusDays(14);
		assertThat(loan.reminderDueOn(due.minusDays(2))).isEmpty();
		assertThat(loan.reminderDueOn(due.minusDays(1))).contains(ReminderKind.DUE_TOMORROW);
		assertThat(loan.reminderDueOn(due)).isEmpty();
		assertThat(loan.reminderDueOn(due.plusDays(1))).contains(ReminderKind.OVERDUE);
		// Never reminded, so any overdue day qualifies (e.g. the app was down for a while).
		assertThat(loan.reminderDueOn(due.plusDays(5))).contains(ReminderKind.OVERDUE);
	}

	@ParameterizedTest
	@EnumSource(value = LoanStatus.class, names = "ACTIVE", mode = EnumSource.Mode.EXCLUDE)
	void onlyActiveLoansGetReminders(LoanStatus status) {
		Loan loan = loanIn(status);
		assertThat(loan.reminderDueOn(TODAY.plusDays(13))).isEmpty();
		assertThat(loan.reminderDueOn(TODAY.plusDays(20))).isEmpty();
		assertThat(loan.ownerNoticeDueOn(TODAY.plusDays(20))).isFalse();
	}

	@Test
	void theOwnerIsToldOnlyWhenTheLoanBecomesOverdue() {
		Loan loan = loanIn(LoanStatus.ACTIVE); // due in 14 days, never reminded
		LocalDate due = TODAY.plusDays(14);
		assertThat(loan.ownerNoticeDueOn(due.minusDays(1))).as("due tomorrow").isFalse();
		assertThat(loan.ownerNoticeDueOn(due)).isFalse();
		assertThat(loan.ownerNoticeDueOn(due.plusDays(1))).isTrue();
		// The weekly reminders after the first are covered in LoanReminderTests, which can
		// record a reminder in the database.
	}

	private static void assertRefused(LoanStatus status, Consumer<Loan> action) {
		Loan loan = loanIn(status);
		assertThatThrownBy(() -> action.accept(loan)).isInstanceOf(LoanRuleException.class);
		assertThat(loan.getStatus()).as("status after a refused change").isEqualTo(status);
	}

	@Test
	void aLoanToSomeoneOutsideTheAppStartsActive() {
		AppUser owner = new AppUser("alex@example.com", "Alex", "{noop}x");
		Loan loan = Loan.toOutsider(new Item(owner, "Catan", null, Category.GAME, true), "Grandma",
				TODAY.plusDays(7), NOW);

		assertThat(loan.getStatus()).isEqualTo(LoanStatus.ACTIVE);
		assertThat(loan.isOutsideApp()).isTrue();
		assertThat(loan.getBorrower()).isNull();
		assertThat(loan.getBorrowerDisplayName()).isEqualTo("Grandma");
		assertThat(loan.isBorrowedBy(1L)).isFalse();
		assertThat(loan.getDecidedAt()).isEqualTo(NOW);
		assertThat(loan.reminderDueOn(TODAY.plusDays(8))).contains(ReminderKind.OVERDUE);

		loan.markReturned(NOW);
		assertThat(loan.getStatus()).isEqualTo(LoanStatus.RETURNED);
	}
}
