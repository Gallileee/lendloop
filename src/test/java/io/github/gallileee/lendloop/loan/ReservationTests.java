package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.calendar.CalendarService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.loan.LoanReminderTests.Sent;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.LanguageResolver;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;

// Asking for a thing for certain days. Catan is out with Sam until `due` (5 days from now); the tent is
// at home.
class ReservationTests extends LoanFriends {

	@Autowired
	LoanReminderJob reminders;

	@Autowired
	CalendarService calendars;

	@Autowired
	AccountDeletionService accountDeletion;

	Item tent;
	LocalDate today;

	@BeforeEach
	void aTentAtHome() {
		tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
		today = dates.today();
	}

	private LocalDate in(int days) {
		return today.plusDays(days);
	}

	private Long ask(AppUser who, Item item, int from, int until) {
		return loanService.request(item.getId(), who.getId(), null, in(from), in(until)).getId();
	}

	private Long reserve(AppUser who, Item item, int from, int until) {
		Long id = ask(who, item, from, until);
		assertThat(loanService.approve(id, alex.getId(), null).getStatus()).isEqualTo(LoanStatus.RESERVED);
		return id;
	}

	private void refused(AppUser who, Item item, int from, int until, String because) throws Exception {
		send(who, "/loans", "itemId", item.getId(), "from", in(from), "until", in(until))
			.andExpect(flash().attribute("error", because));
	}

	private Loan loan(Long id) {
		return loans.findWithParties(id).orElseThrow();
	}

	// Moves a reservation's days, as if time had passed.
	private void setDays(Long id, int from, int until) {
		jdbc.update("update loan set start_date = ?, due_date = ? where id = ?", in(from), in(until), id);
	}

	private String days(int from, int until) {
		return dates.format(in(from)) + " – " + dates.format(in(until));
	}

	@Test
	void fromAskingToGivingBack() throws Exception {
		send(kim, "/loans", "itemId", tent.getId(), "groupId", flat.getId(), "from", in(10), "until", in(20), "message", "By the lake")
			.andExpect(status().is3xxRedirection())
			.andExpect(flash().attribute("message",
					"Asked Alex for “Tent” for " + days(10, 20) + ". You'll see the answer under Loans."));
		Sent asked = mails(1).get(0);
		assertThat(asked.getTo()).containsExactly("alex@example.com");
		assertThat(asked.getText()).contains("Kim would like to borrow “Tent” for " + days(10, 20) + ".").contains("By the lake");
		assertThat(page(alex, "/loans")).contains("Kim wants to borrow Tent").contains(days(10, 20)).contains("Reserve it")
			.contains("1 waiting for your answer");
		assertThat(page(kim, "/loans")).contains("Your requests").contains(days(10, 20));
		Long id = jdbc.queryForObject("select max(id) from loan", Long.class);

		send(alex, "/loans/" + id + "/approve")
			.andExpect(flash().attribute("message", "“Tent” is reserved for Kim for " + days(10, 20) + "."));
		Sent agreed = mails(1).get(0);
		assertThat(agreed.getTo()).containsExactly("kim@example.com");
		assertThat(agreed.getSubject()).isEqualTo("“Tent” is reserved for you: " + days(10, 20));
		assertThat(page(alex, "/loans")).contains("Coming up").contains("reserved for Kim").contains("Handed over");
		assertThat(page(kim, "/loans")).contains("Coming up").contains("Reserved for you. Arrange with Alex")
			.doesNotContain("Handed over");
		assertThat(loans.existsByItemIdAndStatus(tent.getId(), LoanStatus.ACTIVE)).as("still at home").isFalse();

		// On the first day; an hour or a week earlier would do as well.
		send(alex, "/loans/" + id + "/hand-over")
			.andExpect(flash().attribute("message", "Lent “Tent” to Kim until " + dates.format(in(20)) + "."));
		assertThat(loan(id).getStatus()).isEqualTo(LoanStatus.ACTIVE);
		assertThat(page(kim, "/loans")).contains("Borrowed by you").contains("Due " + dates.format(in(20)));
		send(alex, "/loans/" + id + "/hand-over")
			.andExpect(flash().attribute("error", "This reservation was already handed over or called off."));
		send(alex, "/loans/" + id + "/return").andExpect(flash().attributeExists("message"));
		assertThat(page(alex, "/items/" + tent.getId() + "/history")).contains("Kim");
		noMail();
	}

	@Test
	void whatIsOutCanBeReservedForAfterItIsBack() throws Exception {
		refused(kim, catan, 5, 9, "It's lent out and due back on " + dates.format(due) + ". Pick days after that and after today.");
		refused(kim, catan, 1, 2, "It's lent out and due back on " + dates.format(due) + ". Pick days after that and after today.");
		String group = page(kim, "/groups/" + flat.getId());
		assertThat(group).contains("It should be free from " + dates.format(due.plusDays(1))).contains("Reserve for later").contains("min=\"" + due.plusDays(1) + "\"");
		Long id = reserve(kim, catan, 6, 9);

		// Sam still has it, so it can't be handed over, and can't stay longer.
		send(alex, "/loans/" + id + "/hand-over")
			.andExpect(flash().attribute("error", "It's already lent out. Mark it as returned first."));
		send(sam, "/loans/" + loanId + "/extension", "dueDate", in(6))
			.andExpect(flash().attribute("error", "It's reserved from " + dates.format(in(6)) + ", so it has to be back before that."));
		assertThat(page(sam, "/loans")).doesNotContain("Ask for more time");
	}

	// Sam asked for more time before Kim's reservation was agreed to.
	@Test
	void moreTimeThatRunsIntoAReservationCanOnlyBeDeclined() throws Exception {
		send(sam, "/loans/" + loanId + "/extension", "dueDate", in(8)).andExpect(flash().attributeExists("message"));
		assertThat(page(alex, "/loans")).contains("Extend to " + dates.format(in(8)));
		reserve(kim, catan, 7, 9);
		assertThat(page(alex, "/loans")).contains("You have promised it to Kim for " + days(7, 9)).doesNotContain("Extend to");
		send(alex, "/loans/" + loanId + "/extension/accept", "dueDate", in(8))
			.andExpect(flash().attribute("error", "It's reserved from " + dates.format(in(7)) + ", so it has to be back before that."));
		assertThat(loan().getDueDate()).isEqualTo(due);
	}

	@Test
	void anOverdueThingIsTakenUntilToday() throws Exception {
		jdbc.update("update loan set due_date = ? where id = ?", in(-3), loanId);
		refused(kim, catan, 0, 4, "It's lent out and due back on " + dates.format(in(-3)) + ". Pick days after that and after today.");
		ask(kim, catan, 1, 4);
	}

	@Test
	void daysOfTwoReservationsNeverOverlap() throws Exception {
		reserve(kim, tent, 10, 20);
		String because = "It's reserved from " + dates.format(in(10)) + " to " + dates.format(in(20)) + ". Pick other days.";
		for (int[] taken : new int[][] {{10, 20}, {1, 10}, {20, 25}, {12, 13}, {1, 30}}) {
			refused(sam, tent, taken[0], taken[1], because);
		}
		reserve(sam, tent, 1, 9);
		reserve(sam, tent, 21, 21);
		assertThat(page(sam, "/groups/" + flat.getId())).contains(days(1, 9)).contains(days(10, 20)).contains(dates.format(in(21)));
	}

	@Test
	void theOwnerChoosesBetweenRequestsForTheSameDays() throws Exception {
		Long kims = ask(kim, tent, 10, 20);
		Long sams = ask(sam, tent, 15, 25);
		loanService.approve(kims, alex.getId(), null);
		assertThat(page(alex, "/loans")).contains("You have promised it to Kim for " + days(10, 20) + ".").doesNotContain("Reserve it<");
		send(alex, "/loans/" + sams + "/approve").andExpect(flash().attributeExists("error"));
		assertThat(loan(sams).getStatus()).isEqualTo(LoanStatus.REQUESTED);
		send(alex, "/loans/" + sams + "/decline").andExpect(flash().attributeExists("message"));
	}

	@Test
	void lendingNowEndsBeforeTheNextReservation() throws Exception {
		reserve(kim, tent, 10, 20);
		Long sams = loanService.request(tent.getId(), sam.getId(), null).getId();
		assertThat(page(alex, "/loans")).contains("max=\"" + in(9) + "\"").contains("value=\"" + in(9) + "\"");
		String because = "It's reserved from " + dates.format(in(10)) + " to " + dates.format(in(20)) + ", so it has to be back before that.";
		send(alex, "/loans/" + sams + "/approve", "dueDate", in(10)).andExpect(flash().attribute("error", because));
		send(alex, "/loans/outside", "itemId", tent.getId(), "borrowerName", "Grandma", "dueDate", in(12))
			.andExpect(flash().attribute("error", because));
		send(alex, "/loans/" + sams + "/approve", "dueDate", in(9)).andExpect(flash().attributeExists("message"));
	}

	@Test
	void nothingCanBeLentWhileItIsPromisedForToday() throws Exception {
		Long id = reserve(kim, tent, 1, 4);
		loanService.request(tent.getId(), sam.getId(), null);
		setDays(id, 0, 4);
		assertThat(page(alex, "/loans")).contains("You have promised it to Kim").doesNotContain("Lend it");
		assertThat(page(alex, "/items")).contains("Reserved:").contains("for Kim").doesNotContain("someone not on Lendloop");
	}

	@Test
	void aRequestAnsweredOnItsFirstDayIsALoanAtOnce() throws Exception {
		Long id = ask(kim, tent, 0, 3);
		assertThat(page(alex, "/loans")).contains("Lend it until " + dates.format(in(3)));
		send(alex, "/loans/" + id + "/approve", "dueDate", in(200))
			.andExpect(flash().attribute("message", "Lent “Tent” to Kim until " + dates.format(in(3)) + "."));
		assertThat(loan(id).getDueDate()).isEqualTo(in(3));
		assertThat(mails(2).get(1).getSubject()).isEqualTo("Alex is lending you “Tent”");
	}

	@Test
	void earlyIsFineUnlessSomeoneComesBefore() {
		Long kims = reserve(kim, tent, 10, 20);
		reserve(sam, tent, 3, 4);
		assertThatThrownBy(() -> loanService.handOver(kims, alex.getId())).isInstanceOf(LoanRuleException.class)
			.hasMessage("loan.rule.reservedFrom");
	}

	@Test
	void theDaysHaveToMakeSense() throws Exception {
		String because = "Pick a first day from today on, and a last day not before it and at most a year from now.";
		refused(kim, tent, -1, 3, because);
		refused(kim, tent, 5, 4, because);
		refused(kim, tent, 360, LoanService.MAX_LOAN_DAYS + 1, because);
		send(kim, "/loans", "itemId", tent.getId(), "from", in(3))
			.andExpect(flash().attribute("error", "Pick both days, the first and the last."));
		send(kim, "/loans", "itemId", tent.getId(), "until", in(3))
			.andExpect(flash().attribute("error", "Pick both days, the first and the last."));
		// Left empty, as the form sends them: for now, as before.
		send(kim, "/loans", "itemId", tent.getId(), "from", "", "until", "").andExpect(flash().attributeExists("message"));
		assertThat(jdbc.queryForObject("select count(*) from loan where item_id = ? and start_date is null", Long.class, tent.getId())).isOne();
	}

	@Test
	void eitherSideCanCallItOffAndTheOtherIsTold() throws Exception {
		// Alex wasn't emailed about the request, but agreed to it.
		change(alex, user -> user.changeRequestDigest(true));
		Long first = reserve(kim, tent, 10, 20);
		mails(1);
		send(sam, "/loans/" + first + "/cancel").andExpect(status().isNotFound());
		send(kim, "/loans/" + first + "/call-off").andExpect(status().isNotFound());
		send(kim, "/loans/" + first + "/cancel").andExpect(flash().attribute("message", "Called off your reservation of “Tent”."));
		Sent toAlex = mails(1).get(0);
		assertThat(toAlex.getTo()).containsExactly("alex@example.com");
		assertThat(toAlex.getText()).contains("Kim called off the reservation of “Tent” for " + days(10, 20));

		Long second = reserve(kim, tent, 10, 20);
		mails(1);
		send(alex, "/loans/" + second + "/call-off")
			.andExpect(flash().attribute("message", "Called off the reservation of “Tent”. Kim will hear about it."));
		Sent toKim = mails(1).get(0);
		assertThat(toKim.getTo()).containsExactly("kim@example.com");
		assertThat(toKim.getSubject()).isEqualTo("Alex can't lend you “Tent” after all");
		assertThat(loan(second).getStatus()).isEqualTo(LoanStatus.CANCELLED);
		send(alex, "/loans/" + second + "/hand-over").andExpect(flash().attributeExists("error"));
		ask(sam, tent, 10, 20);
	}

	@Test
	void bothAreRemindedOnceTheDayBefore() {
		Long id = reserve(kim, catan, 6, 9);
		mails(2);
		assertThat(reminders.sendReminders(today)).isZero();
		setDays(id, 1, 4);
		assertThat(reminders.sendReminders(today)).isEqualTo(2);
		List<Sent> sent = mails(2);
		assertThat(sent).extracting(mail -> mail.getTo()[0]).containsExactly("kim@example.com", "alex@example.com");
		assertThat(sent.get(0).getSubject()).isEqualTo("“Catan” is reserved for you from " + dates.format(in(1)));
		assertThat(sent.get(1).getText()).contains("Kim has “Catan” reserved")
			.contains("It isn't back yet: Sam has it, and it is due " + dates.format(due) + ".");
		assertThat(reminders.sendReminders(today)).isZero();

		// The reminder of the return is another one.
		loanService.markReturned(loanId, alex.getId());
		loanService.handOver(id, alex.getId());
		jdbc.update("update loan set due_date = ?, last_reminder_on = ? where id = ?", in(1), in(-1), id);
		assertThat(reminders.sendReminders(today)).isOne();
	}

	@Test
	void theRemindersFollowTheSettings() {
		change(kim, user -> user.turnOff(EmailList.BORROWED));
		change(alex, user -> user.turnOff(EmailList.LENT));
		Long id = reserve(kim, tent, 1, 4);
		mails(2);
		assertThat(reminders.sendReminders(today)).isZero();
		assertThat(loan(id).getLastReminderOn()).isEqualTo(today);
	}

	@Test
	void whatNobodyAnsweredOrCameForCloses() throws Exception {
		Long unanswered = ask(sam, tent, 1, 2);
		Long reserved = reserve(kim, tent, 3, 4);
		Long running = reserve(lee(), tent, 6, 7);
		Long now = loanService.request(tent.getId(), kim.getId(), null).getId();
		setDays(unanswered, -3, -1);
		setDays(reserved, -5, -1);
		setDays(running, -2, 0);
		send(alex, "/loans/" + reserved + "/hand-over").andExpect(flash().attribute("error", "Those days have passed."));
		send(alex, "/loans/" + unanswered + "/approve").andExpect(flash().attribute("error", "Those days have passed."));

		assertThat(loanService.expirePast()).isEqualTo(2);
		assertThat(loan(unanswered).getStatus()).isEqualTo(LoanStatus.EXPIRED);
		assertThat(loan(reserved).getStatus()).isEqualTo(LoanStatus.EXPIRED);
		assertThat(loan(running).getStatus()).isEqualTo(LoanStatus.RESERVED);
		assertThat(loan(now).getStatus()).isEqualTo(LoanStatus.REQUESTED);
		assertThat(page(kim, "/loans")).contains("Days passed");
	}

	private AppUser lee() {
		AppUser lee = person("Lee");
		groupService.join(flat.getInviteToken(), lee.getId());
		return lee;
	}

	@Test
	void leavingTheGroupClosesAReservationAndTellsTheOwner() throws Exception {
		Long id = reserve(kim, tent, 10, 20);
		mails(2);
		groupService.leave(flat.getId(), kim.getId());
		assertThat(loan(id).getStatus()).isEqualTo(LoanStatus.LAPSED);
		Sent told = mails(1).get(0);
		assertThat(told.getTo()).containsExactly("alex@example.com");
		assertThat(told.getText()).contains("Kim's reservation of “Tent” for " + days(10, 20) + " was closed");
	}

	@Test
	void aDeletedAccountTakesItsReservationsAlong() throws Exception {
		Long id = reserve(kim, tent, 10, 20);
		mails(2);
		assertThat(accountDeletion.blockers(kim.getId()).any()).isFalse();
		jdbc.update("update app_user set password_hash = ? where id = ?", "{noop}secret", kim.getId());
		assertThat(accountDeletion.delete(kim.getId(), "secret", "127.0.0.1")).isEqualTo(AccountDeletionService.Result.DELETED);
		assertThat(loans.findById(id)).isEmpty();
		assertThat(mails(1).get(0).getText()).contains("Kim is no longer on Lendloop, so the reservation of “Tent” for " + days(10, 20));
	}

	@Test
	void aReservedThingCannotBeDeleted() throws Exception {
		Long id = reserve(kim, tent, 10, 20);
		send(alex, "/items/" + tent.getId() + "/delete")
			.andExpect(flash().attribute("error", "Someone has it reserved. Call the reservation off under Loans first."));
		loanService.callOff(id, alex.getId());
		send(alex, "/items/" + tent.getId() + "/delete").andExpect(flash().attribute("message", "Item deleted."));
	}

	@Test
	void othersSeeTheDaysButNotWho() throws Exception {
		reserve(kim, tent, 10, 20);
		String path = "/groups/" + flat.getId();
		assertThat(page(sam, path)).contains(days(10, 20)).doesNotContain("for Kim").doesNotContain("for you");
		assertThat(page(kim, path)).contains(days(10, 20)).contains(" for you");
		assertThat(page(alex, path)).contains(days(10, 20)).contains(" for Kim");
	}

	@Test
	void strangersCannotAskForDays() throws Exception {
		AppUser stranger = person("Stranger");
		refused(stranger, tent, 10, 20, "That item doesn't exist.");
	}

	@Test
	void theCalendarHasTheDays() {
		reserve(kim, tent, 10, 20);
		DateTimeFormatter day = DateTimeFormatter.BASIC_ISO_DATE;
		String expected = "DTSTART;VALUE=DATE:" + day.format(in(10)) + "\r\nDTEND;VALUE=DATE:" + day.format(in(21));
		assertThat(calendarOf(kim)).contains(expected).contains("“Tent” from Alex\\, reserved");
		assertThat(calendarOf(alex)).contains(expected).contains("“Tent” is reserved for Kim")
			.contains("DTSTART;VALUE=DATE:" + day.format(due));
	}

	private String calendarOf(AppUser user) {
		calendars.makeLink(user.getId());
		String link = calendars.linkOf(user.getId()).orElseThrow();
		return calendars.calendarFor(link.replaceAll(".*/|\\.ics$", "")).orElseThrow();
	}

	@Test
	void inCzechToo() throws Exception {
		change(alex, user -> user.changeLanguage(LanguageResolver.CZECH));
		change(kim, user -> user.changeLanguage(LanguageResolver.CZECH));
		Long id = reserve(kim, tent, 10, 20);
		String days = dates.format(in(10), LanguageResolver.CZECH) + " – " + dates.format(in(20), LanguageResolver.CZECH);
		List<Sent> sent = mails(2);
		assertThat(sent.get(0).getText()).contains("Kim si od vás chce půjčit „Tent“ na " + days);
		assertThat(sent.get(1).getSubject()).isEqualTo("„Tent“ máte rezervováno: " + days);
		loanService.callOff(id, alex.getId());
		assertThat(mails(1).get(0).getSubject()).isEqualTo("Rezervace zrušena: „Tent“ (Alex)");
	}

	@Test
	void theDatabaseRefusesAReservationWithoutDays() {
		Long id = reserve(kim, tent, 10, 20);
		assertThatThrownBy(() -> jdbc.update("update loan set start_date = null where id = ?", id))
			.isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("update loan set start_date = ? where id = ?", in(21), id))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	// What an independent tester found.

	@Test
	void aDeletedAccountLeavesNothingOfItsReservationOnTheLoan() {
		Long id = reserve(kim, tent, 1, 4);
		loanService.handOver(id, alex.getId());
		loanService.markReturned(id, alex.getId());
		jdbc.update("update app_user set password_hash = ? where id = ?", "{noop}secret", kim.getId());
		accountDeletion.delete(kim.getId(), "secret", "127.0.0.1");
		assertThat(jdbc.queryForMap("select borrower_id, start_date, reserved_at from loan where id = ?", id).values())
			.containsOnlyNulls();
		assertThatThrownBy(() -> jdbc.update("update loan set reserved_at = current_timestamp where id = ?", id))
			.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void whatIsReservedFromTodayIsNotFreeNow() throws Exception {
		Long id = reserve(kim, tent, 1, 4);
		String path = "/groups/" + flat.getId();
		assertThat(page(sam, path + "?available=true")).contains("item-" + tent.getId());
		assertThat(page(alex, "/items?state=FREE")).contains("Tent");
		setDays(id, 0, 4);
		send(sam, "/loans", "itemId", tent.getId())
			.andExpect(flash().attribute("error", "Someone has it reserved until " + dates.format(in(4)) + ". Pick days after that."));
		assertThat(page(sam, path + "?available=true")).doesNotContain("item-" + tent.getId());
		assertThat(page(alex, "/items?state=FREE")).doesNotContain("Tent");
		assertThat(page(sam, path)).contains("It should be free from " + dates.format(in(5))).contains("min=\"" + in(5) + "\"");
	}

	@Test
	void theFirstFreeDayIsAfterTheReservationsThatFollow() throws Exception {
		reserve(kim, catan, 6, 8);
		reserve(kim, catan, 9, 9);
		reserve(kim, catan, 12, 13);
		assertThat(page(kim, "/groups/" + flat.getId())).contains("It should be free from " + dates.format(in(10)));
		jdbc.update("update loan set due_date = ? where id = ?", in(-3), loanId);
		assertThat(page(kim, "/groups/" + flat.getId())).contains("Nobody knows yet when it will be free.");
	}

	@Test
	void theOwnerReadsWhetherTheBorrowerWasTold() throws Exception {
		change(kim, user -> user.changeNotifyRequests(false));
		Long id = reserve(kim, tent, 10, 20);
		send(alex, "/loans/" + id + "/call-off").andExpect(flash().attribute("message",
				"Called off the reservation of “Tent”. Kim doesn't get our emails about requests, so tell them yourself."));
		assertThat(page(kim, "/loans")).contains("Reservation called off");
	}

	@Test
	void daysThatPassedAreGoneFromThePagesAtOnce() throws Exception {
		Long asked = ask(kim, tent, 1, 2);
		Long reserved = reserve(sam, tent, 3, 4);
		setDays(asked, -3, -1);
		setDays(reserved, -3, -1);
		assertThat(page(alex, "/loans")).doesNotContain("Tent").doesNotContain("waiting for your answer");
		assertThat(page(sam, "/loans")).doesNotContain("Reserved for you");
		// Neither is in the way of a new one, or of deleting the thing.
		ask(kim, tent, 5, 6);
		assertThat(loan(asked).getStatus()).isEqualTo(LoanStatus.EXPIRED);
		send(alex, "/items/" + tent.getId() + "/delete").andExpect(flash().attribute("message", "Item deleted."));
	}

	@Test
	void handingOverIsOnlyOfferedWhenItCanWork() throws Exception {
		reserve(kim, catan, 6, 9);
		assertThat(page(alex, "/loans")).contains("Sam has it until " + dates.format(due) + ".").doesNotContain("Handed over");
		loanService.markReturned(loanId, alex.getId());
		assertThat(page(alex, "/loans")).contains("Handed over").contains("Have you given it to Kim already?");
		reserve(sam, catan, 2, 3);
		assertThat(page(alex, "/loans")).contains("Sam has it reserved first, for " + days(2, 3) + ".")
			.containsOnlyOnce(">Handed over<");
	}

	@Test
	void whoHasItAndReservedTheNextDaysKeepsIt() throws Exception {
		Long next = reserve(sam, catan, 6, 9);
		setDays(next, 1, 4);
		jdbc.update("update loan set due_date = ? where id = ?", in(0), loanId);
		mails(2);
		assertThat(reminders.sendReminders(today)).isEqualTo(2);
		List<Sent> sent = mails(2);
		assertThat(sent.get(0).getText()).contains("You have “Catan” from Alex already").doesNotContain("pick it up");
		assertThat(sent.get(1).getText()).contains("Sam has “Catan” already");
		send(alex, "/loans/" + next + "/hand-over").andExpect(flash().attributeExists("message"));
		assertThat(loan().getStatus()).isEqualTo(LoanStatus.RETURNED);
		assertThat(loan(next).getStatus()).isEqualTo(LoanStatus.ACTIVE);
	}

	@Test
	void theBorrowerReadsThatSomeoneStillHasIt() {
		Long id = reserve(kim, catan, 6, 9);
		setDays(id, 1, 4);
		mails(2);
		reminders.sendReminders(today);
		assertThat(mails(2).get(0).getText()).contains("Someone else still has it right now, so ask Alex").doesNotContain("Sam");
	}

	@Test
	void whoeverWaitsIsToldWhenItIsReallyFree() throws Exception {
		AppUser lee = lee();
		send(lee, "/loans/watch", "itemId", catan.getId()).andExpect(flash().attributeExists("message"));
		Long id = reserve(kim, catan, 6, 9);
		reserve(kim, catan, 20, 21);
		setDays(id, 0, 3);
		mails(4);
		loanService.markReturned(loanId, alex.getId());
		noMail();
		loanService.cancel(id, kim.getId());
		List<Sent> sent = mails(2);
		Sent back = sent.stream().filter(mail -> mail.getSubject().contains("is back")).findFirst().orElseThrow();
		assertThat(back.getTo()).containsExactly("lee@example.com");
		assertThat(back.getText()).contains("These days are reserved already: " + days(20, 21));
	}

	@Test
	void theOldestRequestComesFirst() throws Exception {
		Item grill = items.save(new Item(alex, "Grill", null, Category.KITCHEN, true));
		Long now = loanService.request(grill.getId(), sam.getId(), null).getId();
		ask(kim, tent, 30, 31);
		jdbc.update("update loan set requested_at = ? where id = ?",
				java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(864000)), now);
		assertThat(loanService.overview(alex.getId()).incomingRequests()).extracting(l -> l.getItem().getName())
			.containsExactly("Grill", "Tent");
	}

	@Test
	void everyButtonSaysWhatItIsAbout() throws Exception {
		reserve(kim, tent, 10, 20);
		reserve(kim, tent, 30, 31);
		assertThat(page(alex, "/loans")).contains("aria-label=\"Call off: Tent, " + days(10, 20) + "\"")
			.contains("aria-label=\"Call off: Tent, " + days(30, 31) + "\"");
		assertThat(page(sam, "/groups/" + flat.getId()).replaceAll("<[^>]*>", "").replaceAll("\\s+", " "))
			.contains(days(10, 20) + ", " + days(30, 31));
	}
}
