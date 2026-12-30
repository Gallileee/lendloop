package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.loan.LoanReminderTests.Sent;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.LanguageResolver;
import jakarta.mail.internet.MimeMessage;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.mail.MailSendException;

// Whoever asked for a thing someone else got, and the line for things that are taken.
class WaitingListTests extends LoanFriends {

	@Autowired
	WaitingTurns turns;

	@Autowired
	WaitingList list;

	AppUser lee;
	Item tent;
	LocalDate today;

	@BeforeEach
	void leeIsInTheGroupTooAndTheTentIsAtHome() {
		lee = person("Lee");
		groupService.join(flat.getInviteToken(), lee.getId());
		tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
		today = dates.today();
	}

	private LocalDate in(int days) {
		return today.plusDays(days);
	}

	private String days(int from, int until) {
		return dates.format(in(from)) + " – " + dates.format(in(until));
	}

	private Long ask(AppUser who, Item item, int from, int until) {
		return loanService.request(item.getId(), who.getId(), null, in(from), in(until)).getId();
	}

	private Long reserve(AppUser who, Item item, int from, int until) {
		Long id = ask(who, item, from, until);
		loanService.approve(id, alex.getId(), null);
		return id;
	}

	private LoanStatus statusOf(Long id) {
		return loans.findById(id).orElseThrow().getStatus();
	}

	private void join(AppUser who) throws Exception {
		send(who, "/loans/waiting", "itemId", catan.getId(), "groupId", flat.getId())
			.andExpect(flash().attribute("message", "You're in line for “Catan”. We'll email you when it's your turn."));
	}

	private void joinDays(AppUser who, Item item, int from, int until) throws Exception {
		send(who, "/loans/waiting", "itemId", item.getId(), "from", in(from), "until", in(until))
			.andExpect(flash().attributeExists("message"));
	}

	private void refused(AppUser who, Item item, String because) throws Exception {
		send(who, "/loans/waiting", "itemId", item.getId()).andExpect(flash().attribute("error", because));
	}

	private void giveBack() throws Exception {
		send(alex, "/loans/" + loanId + "/return").andExpect(flash().attributeExists("message"));
	}

	private long entries() {
		return jdbc.queryForObject("select count(*) from waiting", Long.class);
	}

	private Long entryOf(AppUser who) {
		return jdbc.queryForObject("select id from waiting where user_id = ?", Long.class, who.getId());
	}

	// As if a day had passed for whoever has a turn.
	private void turnsPass() {
		jdbc.update("update waiting set turn_until = ? where turn_until is not null", Timestamp.from(Instant.now().minusSeconds(1)));
	}

	private void requestsGrowOld() {
		jdbc.update("update loan set requested_at = ? where status = 'REQUESTED'", Timestamp.from(Instant.now().minusSeconds(90000)));
	}

	private void told(String... names) {
		assertThat(mails(names.length)).extracting(mail -> mail.getTo()[0].replace("@example.com", "")).containsExactly(names);
	}

	// Requests that can't be met any more.

	@Test
	void whoeverAskedForDaysSomeoneElseGotIsToldAndWaitsInLine() throws Exception {
		Long kims = ask(kim, tent, 10, 20);
		Long lees = loanService.request(tent.getId(), lee.getId(), "By the lake", in(18), in(22)).getId();
		Long sams = ask(sam, tent, 21, 25);
		mails(3);
		send(alex, "/loans/" + kims + "/approve").andExpect(flash().attribute("message", "“Tent” is reserved for Kim for "
				+ days(10, 20) + ". Someone else asked for it too. They hear about it from us and wait in line."));
		assertThat(statusOf(lees)).isEqualTo(LoanStatus.TAKEN);
		assertThat(statusOf(sams)).as("doesn't overlap").isEqualTo(LoanStatus.REQUESTED);

		Sent mail = mails(2).stream().filter(m -> m.getTo()[0].startsWith("lee")).findFirst().orElseThrow();
		assertThat(mail.getSubject()).isEqualTo("Someone else got “Tent”");
		assertThat(mail.getText()).contains("You asked to borrow “Tent” from Alex for " + days(18, 22))
			.contains("you're in line for it now")
			.contains("The nearest free days: " + days(0, 9) + ", from " + dates.format(in(21)))
			.contains("you can ask for " + days(21, 25) + " instead")
			.contains("/unsubscribe").doesNotContain("Kim").doesNotContain("Sam");
		// The owner has nothing to clean up, and Lee sees the same as in the email.
		assertThat(page(alex, "/loans")).contains("1 waiting for your answer").contains("Sam wants to borrow Tent")
			.doesNotContain("Lee wants").contains("Went to someone else");
		assertThat(page(lee, "/loans")).contains("In line for", "Someone else got it", days(18, 22), days(21, 25) + " instead")
			.doesNotContain("Kim").doesNotContain("Your requests");
	}

	@Test
	void otherDaysAreOnePressAndEndTheWait() throws Exception {
		Long kims = ask(kim, tent, 10, 20);
		Long lees = loanService.request(tent.getId(), lee.getId(), "By the lake", in(18), in(22)).getId();
		loanService.approve(kims, alex.getId(), null);
		Long entry = entryOf(lee);
		send(kim, "/loans/waiting/" + entry + "/ask", "from", in(21), "until", in(25))
			.andExpect(flash().attribute("error", "You're not waiting for this any more."));
		send(lee, "/loans/waiting/" + entry + "/ask", "from", in(19), "until", in(25)).andExpect(flash().attributeExists("error"));
		assertThat(entries()).as("a refused press loses nothing").isOne();
		send(lee, "/loans/waiting/" + entry + "/ask", "from", in(21), "until", in(25)).andExpect(flash().attribute("message",
				"Asked Alex for “Tent” for " + days(21, 25) + ". You'll see the answer under Loans."));
		assertThat(entries()).isZero();
		assertThat(loans.findById(lees + 1).orElseThrow().getMessage()).isEqualTo("By the lake");
	}

	@Test
	void everyWayOfGivingAThingAwayClosesWhatItGetsInTheWayOf() throws Exception {
		Long now = loanService.request(tent.getId(), lee.getId(), null).getId();
		Long soon = ask(sam, tent, 3, 6);
		Long later = ask(kim, tent, 30, 32);
		send(alex, "/loans/outside", "itemId", tent.getId(), "borrowerName", "Grandma", "dueDate", in(4)).andExpect(
				flash().attribute("message", "Lent “Tent” to Grandma until " + dates.format(in(4))
						+ ". 2 other people asked for it too. They hear about it from us and wait in line."));
		assertThat(List.of(statusOf(now), statusOf(soon), statusOf(later)))
			.containsExactly(LoanStatus.TAKEN, LoanStatus.TAKEN, LoanStatus.REQUESTED);

		// More time.
		Long kims = ask(lee, catan, 7, 8);
		loanService.askForExtension(loanId, sam.getId(), in(7), null);
		loanService.acceptExtension(loanId, alex.getId(), in(7));
		assertThat(statusOf(kims)).isEqualTo(LoanStatus.TAKEN);

		// Handing over early.
		Item grill = items.save(new Item(alex, "Grill", null, Category.KITCHEN, true));
		Long reserved = reserve(kim, grill, 5, 6);
		Long asked = loanService.request(grill.getId(), lee.getId(), null).getId();
		loanService.handOver(reserved, alex.getId());
		assertThat(statusOf(asked)).isEqualTo(LoanStatus.TAKEN);
	}

	@Test
	void aRequestForNowStaysOpenWhileTheThingIsAtHome() {
		Long now = loanService.request(tent.getId(), lee.getId(), null).getId();
		reserve(kim, tent, 10, 20);
		assertThat(statusOf(now)).isEqualTo(LoanStatus.REQUESTED);
		assertThat(entries()).isZero();
	}

	@Test
	void anOwnLoanDoesntCloseTheirOtherRequest() {
		Long next = ask(sam, catan, 7, 9);
		loanService.askForExtension(loanId, sam.getId(), in(7), null);
		loanService.acceptExtension(loanId, alex.getId(), in(7));
		assertThat(statusOf(next)).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void whoeverCantBeEmailedStillSeesItAndCanAsk() throws Exception {
		Long kims = ask(kim, tent, 10, 20);
		Long lees = ask(lee, tent, 10, 20);
		mails(2);
		change(lee, user -> user.turnOff(EmailList.REQUESTS));
		loanService.approve(kims, alex.getId(), null);
		told("kim");
		assertThat(statusOf(lees)).isEqualTo(LoanStatus.TAKEN);
		assertThat(page(lee, "/loans")).contains("Someone else got it", "We can&#39;t email you when it&#39;s your turn");
		loanService.cancel(kims, kim.getId());
		told("alex");
		turns.moveOn(tent.getId());
		assertThat(jdbc.queryForObject("select turn_until from waiting", Timestamp.class)).as("no turn they wouldn't know of").isNull();
		assertThat(page(lee, "/loans")).contains("Free now");
		send(lee, "/loans/waiting/" + entryOf(lee) + "/ask").andExpect(flash().attributeExists("message"));
		assertThat(entries()).isZero();
	}

	@Test
	void nobodyIsOfferedDaysOfAThingThatIsOverdue() throws Exception {
		join(kim);
		assertThat(page(kim, "/loans")).contains("Free days nearby", " instead<");
		jdbc.update("update loan set due_date = ? where id = ?", in(-3), loanId);
		assertThat(page(kim, "/loans")).contains("Nobody knows when it will be free").doesNotContain("Free days nearby", " instead<");
	}

	// Turns.

	@Test
	void oneAfterAnotherHasATurnInTheOrderTheyAsked() throws Exception {
		join(lee);
		join(kim);
		send(lee, "/loans/waiting", "itemId", catan.getId());
		assertThat(entries()).as("asking twice is one entry").isEqualTo(2);
		assertThat(page(kim, "/groups/" + flat.getId())).contains("You&#39;re in line");

		giveBack();
		Sent mail = mails(1).get(0);
		assertThat(mail.getTo()).containsExactly("lee@example.com");
		assertThat(mail.getSubject()).isEqualTo("“Catan” is free and it's your turn");
		assertThat(mail.getText()).contains("You waited for “Catan” from Alex").contains("https://lendloop.test/loans")
			.contains("nobody else in your groups can ask").contains("/unsubscribe").doesNotContain("Sam").doesNotContain("Kim");
		assertThat(page(lee, "/loans")).contains("Your turn", ">Ask Alex<", "1 waiting for your answer");
		assertThat(page(kim, "/loans")).contains("someone who waited longer can ask first").doesNotContain("Lee");

		// Again and again: nobody hears twice.
		turns.moveOn(catan.getId());
		turns.moveAllOn();
		noMail();

		turnsPass();
		turns.moveAllOn();
		told("kim");
		assertThat(jdbc.queryForList("select user_id from waiting", Long.class)).containsExactly(kim.getId());
		turnsPass();
		turns.moveAllOn();
		noMail();
		assertThat(entries()).isZero();
	}

	@Test
	void duringATurnOnlyTheOwnerCanLendItToSomeoneElse() throws Exception {
		join(lee);
		giveBack();
		told("lee");
		String first = "Someone who waited for it can ask first. You can wait too, or pick days further away.";
		assertThat(page(kim, "/groups/" + flat.getId())).contains("Someone is first in line", "Wait for it");
		send(kim, "/loans", "itemId", catan.getId(), "groupId", flat.getId()).andExpect(flash().attribute("error", first))
			.andExpect(flash().attributeExists("waitOffer"));
		send(kim, "/loans", "itemId", catan.getId(), "from", in(3), "until", in(5)).andExpect(flash().attribute("error", first));
		join(kim);
		// Far enough away it isn't in the way.
		send(sam, "/loans", "itemId", catan.getId(), "from", in(40), "until", in(41)).andExpect(flash().attributeExists("message"));
		told("alex");

		loanService.lendToOutsider(catan.getId(), alex.getId(), "Grandma", in(3));
		Sent over = mails(1).get(0);
		assertThat(over.getTo()).containsExactly("lee@example.com");
		assertThat(over.getText()).contains("You keep your place in line").doesNotContain("Grandma");
		assertThat(entries()).isEqualTo(2);
		loanService.markReturned(jdbc.queryForObject("select id from loan where borrower_name = 'Grandma'", Long.class), alex.getId());
		told("lee");
	}

	@Test
	void askingUsesTheTurnAndTheNextHearsOnceTheOwnerHadADay() throws Exception {
		join(lee);
		join(kim);
		giveBack();
		told("lee");
		send(lee, "/loans/waiting/" + entryOf(lee) + "/ask").andExpect(flash().attributeExists("message"));
		told("alex");
		turns.moveAllOn();
		noMail();
		requestsGrowOld();
		turns.moveAllOn();
		told("kim");
	}

	@Test
	void theNextHearsAtOnceWhenTheFirstIsDeclinedOrGivesUp() throws Exception {
		join(lee);
		join(kim);
		giveBack();
		told("lee");
		Long request = loanService.request(catan.getId(), lee.getId(), null).getId();
		told("alex");
		loanService.decline(request, alex.getId());
		assertThat(mails(2)).extracting(m -> m.getTo()[0]).containsExactlyInAnyOrder("lee@example.com", "kim@example.com");
		joinDays(sam, catan, 0, 3);
		send(lee, "/loans/waiting/" + entryOf(kim) + "/stop");
		assertThat(entries()).as("not for others").isEqualTo(2);
		send(kim, "/loans/waiting/" + entryOf(kim) + "/stop")
			.andExpect(flash().attribute("message", "You're not waiting for it any more."));
		told("sam");
	}

	@Test
	void daysThatGetFreeAreForWhoeverWaitsForThem() throws Exception {
		Long reservation = reserve(kim, tent, 10, 20);
		mails(2);
		send(lee, "/loans", "itemId", tent.getId(), "groupId", flat.getId(), "from", in(8), "until", in(12))
			.andExpect(flash().attributeExists("waitOffer"));
		joinDays(lee, tent, 8, 12);
		joinDays(sam, tent, 11, 14);
		joinDays(sam, tent, 15, 16);
		assertThat(page(lee, "/groups/" + flat.getId())).contains("In line for", days(8, 12));
		loanService.callOff(reservation, alex.getId());
		// Lee, and Sam for the days that don't overlap Lee's.
		var sent = mails(3);
		assertThat(sent).extracting(Sent::getSubject).contains("“Tent” is free for " + days(8, 12) + " and it's your turn",
				"“Tent” is free for " + days(15, 16) + " and it's your turn")
			.doesNotContain("“Tent” is free for " + days(11, 14) + " and it's your turn");
		send(lee, "/loans/waiting/" + jdbc.queryForObject("select id from waiting where user_id = ?", Long.class, lee.getId()) + "/ask")
			.andExpect(flash().attribute("message", "Asked Alex for “Tent” for " + days(8, 12) + ". You'll see the answer under Loans."));
	}

	@Test
	void waitingForDaysThatAreOnlyPartlyFreeBlocksNobody() throws Exception {
		reserve(kim, tent, 10, 12);
		joinDays(lee, tent, 10, 20);
		ask(sam, tent, 14, 20);
	}

	@Test
	void whatAStoppedServerMissedIsMadeUpFor() throws Exception {
		join(lee);
		join(kim);
		// Back, and the server stopped before anyone was told.
		jdbc.update("update loan set status = 'RETURNED', active_item_id = null, returned_at = current_timestamp where id = ?", loanId);
		send(sam, "/loans", "itemId", catan.getId()).andExpect(flash().attributeExists("error"));
		turns.moveAllOn();
		told("lee");
		// Sam's attempt moves the line in the background too; what it writes down after the email must not come later.
		await().until(() -> jdbc.queryForObject("select count(*) from waiting where user_id = ? and told_at is not null", Long.class, lee.getId()) == 1);
		// It stopped again after giving the turn, before the email, and slept through the whole of it.
		jdbc.update("update waiting set told_at = null, turn_until = ? where user_id = ?", Timestamp.from(Instant.now().minusSeconds(5)), lee.getId());
		turns.moveAllOn();
		told("lee");
		assertThat(jdbc.queryForObject("select turn_until from waiting where user_id = ?", Timestamp.class, lee.getId()).toInstant())
			.as("a whole day from now").isAfter(Instant.now().plusSeconds(86000));
	}

	@Test
	void whenTheEmailFailsTheNextHasTheTurn() throws Exception {
		join(lee);
		join(kim);
		doThrow(new MailSendException("down")).doNothing().when(mailSender).send(any(MimeMessage.class));
		giveBack();
		told("lee", "kim");
		assertThat(jdbc.queryForList("select user_id from waiting where turn_until is not null", Long.class)).containsExactly(kim.getId());
		assertThat(entries()).as("Lee keeps the place").isEqualTo(2);
		turnsPass();
		doNothing().when(mailSender).send(any(MimeMessage.class));
		jdbc.update("update waiting set claimed_at = ? where user_id = ?", Timestamp.from(Instant.now().minusSeconds(3700)), lee.getId());
		turns.moveAllOn();
		told("lee");
	}

	@Test
	void whoeverGetsTheThingStopsWaiting() throws Exception {
		join(lee);
		joinDays(lee, catan, 1, 3);
		loanService.markReturned(loanId, alex.getId());
		Long now = loanService.request(catan.getId(), lee.getId(), null).getId();
		assertThat(entries()).isLessThanOrEqualTo(1);
		loanService.approve(now, alex.getId(), in(9));
		assertThat(entries()).isZero();
	}

	// Who may wait for what.

	@Test
	void theButtonIsOnlyThereForOthersThingsThatAreTaken() throws Exception {
		String button = "Wait for it";
		String path = "/groups/" + flat.getId();
		assertThat(page(kim, path)).contains(button);
		assertThat(page(sam, path)).doesNotContain(button);
		assertThat(page(alex, path)).doesNotContain(button);
		giveBack();
		assertThat(page(kim, path)).doesNotContain(button);
	}

	@Test
	void nobodySeesWhoIsWaiting() throws Exception {
		String before = page(alex, "/loans").replaceAll("name=\"_csrf\"[^>]*", "");
		join(kim);
		assertThat(page(alex, "/loans").replaceAll("name=\"_csrf\"[^>]*", "")).isEqualTo(before);
		assertThat(page(lee, "/groups/" + flat.getId())).contains("Wait for it").doesNotContain("In line for");
		noMail();
	}

	@Test
	void onlyThingsOfOthersInMyGroupsThatAreTakenCanBeWaitedFor() throws Exception {
		AppUser stranger = person("Stranger");
		String missing = "That item doesn't exist.";
		refused(stranger, catan, missing);
		send(stranger, "/loans/waiting", "itemId", catan.getId(), "from", in(-5), "until", in(1)).andExpect(flash().attribute("error", missing));
		send(stranger, "/loans", "itemId", catan.getId()).andExpect(flash().attribute("error", missing))
			.andExpect(flash().attributeCount(1));
		refused(alex, catan, "That's your own item.");
		refused(sam, catan, "You have it right now.");
		refused(kim, tent, "It's free. You can ask to borrow it.");
		send(kim, "/loans/waiting", "itemId", tent.getId(), "from", in(1), "until", in(2))
			.andExpect(flash().attribute("error", "Those days are free. You can ask for them."));
		send(kim, "/loans/waiting", "itemId", catan.getId(), "from", in(1)).andExpect(flash().attributeExists("error"));
		Item secret = items.save(new Item(alex, "Diary", null, Category.OTHER, false));
		loanService.lendToOutsider(secret.getId(), alex.getId(), "Grandma", due);
		refused(kim, secret, missing);
		send(kim, "/loans/waiting", "itemId", 999999).andExpect(flash().attribute("error", missing));
		send(kim, "/loans/waiting/999999/ask").andExpect(flash().attribute("error", "You're not waiting for this any more."));
		assertThat(entries()).isZero();
	}

	@Test
	void notForMoreThanAFewDifferentDays() throws Exception {
		for (int i = 0; i < WaitingList.MAX_PER_ITEM; i++) {
			joinDays(kim, catan, 1, 2 + i);
		}
		refused(kim, catan, "You can wait for the same thing for at most 5 different days. Stop waiting for some first.");
	}

	@Test
	void someoneWhoCantBeEmailedIsToldRightAway() throws Exception {
		change(kim, user -> user.turnOff(EmailList.REQUESTS));
		refused(kim, catan, "We'd tell you by email, and you have emails about borrow requests turned off. "
				+ "Turn them on in Settings first.");
		AppUser unconfirmed = users.save(new AppUser("new@example.com", "New", "{noop}x"));
		groupService.join(flat.getInviteToken(), unconfirmed.getId());
		refused(unconfirmed, catan, "We'd tell you by email, so confirm your email address first.");
	}

	@Test
	void unsubscribingLaterStopsTheEmailAndTheTurn() throws Exception {
		join(kim);
		join(lee);
		change(kim, user -> user.turnOff(EmailList.REQUESTS));
		assertThat(page(kim, "/groups/" + flat.getId())).contains("We can&#39;t tell you: request emails are off", "/loans/waiting/stop");
		giveBack();
		told("lee");
		assertThat(entries()).isEqualTo(2);
	}

	// Ways it ends.

	@Test
	void theyCanTakeItBackButNotForOthers() throws Exception {
		join(kim);
		send(lee, "/loans/waiting/stop", "itemId", catan.getId(), "groupId", flat.getId());
		assertThat(entries()).isEqualTo(1);
		send(kim, "/loans/waiting/stop", "itemId", catan.getId(), "groupId", flat.getId())
			.andExpect(flash().attribute("message", "You're not waiting for it any more."));
		giveBack();
		noMail();
	}

	@Test
	void leavingTheGroupEndsItAndPassesTheTurnOn() throws Exception {
		join(kim);
		join(lee);
		giveBack();
		told("kim");
		send(kim, "/groups/" + flat.getId() + "/leave").andExpect(status().is3xxRedirection());
		told("lee");
		send(alex, "/groups/" + flat.getId() + "/members/" + lee.getId() + "/remove");
		assertThat(entries()).isZero();
	}

	@Test
	void itStaysWhileTheyShareAnotherGroupAndEndsWhenThatIsDeleted() throws Exception {
		AppGroup other = group("Climbers", alex, kim);
		join(kim);
		join(lee);
		send(kim, "/groups/" + flat.getId() + "/leave");
		assertThat(entries()).isEqualTo(2);
		send(alex, "/groups/" + other.getId() + "/delete", "confirmName", "Climbers");
		assertThat(entries()).as("Lee still shares the flat").isEqualTo(1);
	}

	@Test
	void whoeverWaitedForAThingThatIsntLentAnyMoreIsTold() throws Exception {
		join(kim);
		send(alex, "/items/" + catan.getId(), "name", "Catan", "category", "GAME", "available", "true");
		assertThat(entries()).as("a normal edit").isEqualTo(1);
		send(alex, "/items/" + catan.getId(), "name", "Catan", "category", "GAME", "_available", "on");
		assertThat(entries()).isZero();
		Sent mail = mails(1).get(0);
		assertThat(mail.getTo()).containsExactly("kim@example.com");
		assertThat(mail.getSubject()).isEqualTo("Alex doesn't lend “Catan” any more");
	}

	@Test
	void whoeverAskedForAThingThatIsDeletedIsTold() throws Exception {
		loanService.request(tent.getId(), kim.getId(), null);
		ask(lee, tent, 5, 6);
		mails(2);
		send(alex, "/items/" + tent.getId() + "/delete").andExpect(flash().attribute("message", "Item deleted."));
		assertThat(mails(2)).allSatisfy(m -> assertThat(m.getSubject()).isEqualTo("Alex doesn't lend “Tent” any more"))
			.extracting(m -> m.getTo()[0]).containsExactlyInAnyOrder("kim@example.com", "lee@example.com");
	}

	@Test
	void aDeletedAccountPassesOnItsTurnAndItsDays() throws Exception {
		join(kim);
		join(lee);
		giveBack();
		told("kim");
		reserve(kim, tent, 10, 20);
		mails(2);
		joinDays(sam, tent, 12, 13);
		send(kim, "/settings/delete", "currentPassword", "secret").andExpect(status().is3xxRedirection());
		assertThat(users.existsById(kim.getId())).isFalse();
		assertThat(mails(3)).extracting(Sent::getSubject).contains("“Catan” is free and it's your turn",
				"“Tent” is free for " + days(12, 13) + " and it's your turn");
	}

	@Test
	void whoeverWaitedForThingsOfADeletedAccountIsToldOnce() throws Exception {
		Item skis = items.save(new Item(kim, "Skis", null, Category.OUTDOOR, true));
		Item sled = items.save(new Item(kim, "Sled", null, Category.OUTDOOR, true));
		for (Item item : List.of(skis, sled)) {
			loanService.lendToOutsider(item.getId(), kim.getId(), "Grandma", due);
			send(lee, "/loans/waiting", "itemId", item.getId()).andExpect(flash().attributeExists("message"));
		}
		send(kim, "/settings/delete", "currentPassword", "secret").andExpect(status().is3xxRedirection());
		assertThat(users.existsById(kim.getId())).isFalse();
		assertThat(mails(1).get(0).getSubject()).isEqualTo("Kim doesn't lend “Skis”, “Sled” any more");
	}

	@Test
	void daysThatPassedAreGone() throws Exception {
		joinDays(kim, catan, 1, 2);
		jdbc.update("update waiting set start_date = ?, due_date = ?", in(-3), in(-1));
		assertThat(page(kim, "/loans")).doesNotContain("In line for");
		turns.moveAllOn();
		assertThat(entries()).isZero();
		noMail();
	}

	@Test
	void inCzechToo() throws Exception {
		change(lee, user -> user.changeLanguage(LanguageResolver.CZECH));
		Long kims = ask(kim, tent, 10, 20);
		ask(lee, tent, 10, 20);
		mails(2);
		loanService.approve(kims, alex.getId(), null);
		Sent mail = mails(2).stream().filter(m -> m.getTo()[0].startsWith("lee")).findFirst().orElseThrow();
		assertThat(mail.getSubject()).isEqualTo("„Tent“ dostal někdo jiný");
		assertThat(mail.getText()).contains("Nejbližší volné dny: ").contains(", od " + dates.format(in(21), LanguageResolver.CZECH));
		loanService.callOff(kims, alex.getId());
		assertThat(mails(2)).extracting(Sent::getSubject).anyMatch(s -> s.contains("vy jste na řadě"));
	}

	// What an independent tester found.

	private void mailServerRefuses(String... names) {
		org.mockito.Mockito.doAnswer(invocation -> {
			String to = ((MimeMessage) invocation.getArgument(0)).getAllRecipients()[0].toString();
			if (names.length == 0 || java.util.Arrays.stream(names).anyMatch(n -> to.startsWith(n + "@"))) {
				throw new MailSendException("refused");
			}
			return null;
		}).when(mailSender).send(any(MimeMessage.class));
	}

	private void settle() {
		mails(1);
		turns.moveAllOn();
		org.mockito.Mockito.clearInvocations(mailSender);
	}

	@Test
	void whoeverCantBeReachedBlocksNobody() throws Exception {
		join(lee);
		mailServerRefuses("lee");
		giveBack();
		settle();
		send(kim, "/loans", "itemId", catan.getId()).andExpect(flash().attributeExists("message"));
		assertThat(entries()).as("Lee keeps the place").isOne();
	}

	@Test
	void aMailServerThatIsDownBlocksNobodyEvenInTheLine() throws Exception {
		join(lee);
		join(kim);
		mailServerRefuses();
		loanService.markReturned(loanId, alex.getId());
		org.awaitility.Awaitility.await().untilAsserted(() -> assertThat(page(kim, "/loans")).contains("Free now"));
		assertThat(page(lee, "/loans")).contains("Free now");
		send(kim, "/loans/waiting/" + entryOf(kim) + "/ask").andExpect(flash().attributeExists("message"));
	}

	@Test
	void whoeverCouldntBeReachedIsToldLater() throws Exception {
		join(lee);
		mailServerRefuses();
		giveBack();
		settle();
		doNothing().when(mailSender).send(any(MimeMessage.class));
		turns.moveAllOn();
		noMail();
		jdbc.update("update waiting set claimed_at = ?", Timestamp.from(Instant.now().minusSeconds(3700)));
		turns.moveAllOn();
		told("lee");
		assertThat(page(lee, "/loans")).contains("Your turn");
	}

	@Test
	void aTurnWhoseEmailWasBeingSentWhenTheServerStoppedIsAnnouncedAgain() throws Exception {
		join(lee);
		giveBack();
		told("lee");
		jdbc.update("update waiting set told_at = null, claimed_at = ?", Timestamp.from(Instant.now().minusSeconds(30)));
		turns.moveAllOn();
		noMail();
		jdbc.update("update waiting set claimed_at = ?", Timestamp.from(Instant.now().minusSeconds(700)));
		turns.moveAllOn();
		told("lee");
		turns.moveAllOn();
		noMail();
	}

	@Test
	void aTurnThatEndsWhileItsEmailIsBeingSentIsTakenBackAfterwards() throws Exception {
		join(lee);
		var sending = new java.util.concurrent.CountDownLatch(1);
		var lent = new java.util.concurrent.CountDownLatch(1);
		org.mockito.Mockito.doAnswer(invocation -> {
			sending.countDown();
			lent.await(10, java.util.concurrent.TimeUnit.SECONDS);
			return null;
		}).doNothing().when(mailSender).send(any(MimeMessage.class));
		giveBack();
		assertThat(sending.await(10, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
		loanService.lendToOutsider(catan.getId(), alex.getId(), "Grandma", in(3));
		lent.countDown();
		assertThat(mails(2)).extracting(Sent::getSubject)
			.containsExactly("“Catan” is free and it's your turn", "“Catan” went to someone else after all");
		noMail();
		assertThat(entries()).as("Lee keeps the place").isOne();
	}

	// Left behind by a leave that overlapped something else, or by an older version.
	@Test
	void aLeftoverOfSomeoneOutsideTheGroupIsHarmlessAndCleanedUp() throws Exception {
		join(lee);
		joinDays(lee, catan, 1, 9);
		jdbc.update("delete from group_member where user_id = ?", lee.getId());
		assertThat(page(lee, "/loans")).doesNotContain("Catan");
		jdbc.update("update waiting set turn_until = ? where start_date is null", Timestamp.from(Instant.now().plusSeconds(1000)));
		assertThat(page(lee, "/loans")).doesNotContain("Catan").doesNotContain("waiting for your answer");
		jdbc.update("update loan set status = 'RETURNED', active_item_id = null, returned_at = current_timestamp where id = ?", loanId);
		send(kim, "/loans", "itemId", catan.getId()).andExpect(flash().attributeExists("message"));
		told("alex");
		turns.moveAllOn();
		assertThat(entries()).isZero();
		noMail();
	}

	@Test
	void aThingThatIsntLentAnyMoreClosesItsRequests() throws Exception {
		Long now = loanService.request(tent.getId(), kim.getId(), null).getId();
		Long later = ask(lee, tent, 5, 6);
		Long promised = reserve(sam, tent, 20, 21);
		mails(4);
		send(alex, "/items/" + tent.getId(), "name", "Tent", "category", "OUTDOOR", "_available", "on");
		assertThat(List.of(statusOf(now), statusOf(later), statusOf(promised)))
			.containsExactly(LoanStatus.DECLINED, LoanStatus.DECLINED, LoanStatus.RESERVED);
		assertThat(mails(2)).allSatisfy(m -> assertThat(m.getSubject()).isEqualTo("Alex doesn't lend “Tent” any more"))
			.extracting(m -> m.getTo()[0]).containsExactlyInAnyOrder("kim@example.com", "lee@example.com");
	}

	// Before V28 such requests stayed open. Also: a request for now when a reservation begins.
	@Test
	void requestsThatWereAlreadyImpossibleAreClosedByTheRegularCheck() throws Exception {
		Long kims = ask(kim, catan, 7, 9);
		Long lees = ask(lee, catan, 8, 12);
		Long fine = ask(sam, catan, 20, 21);
		mails(3);
		jdbc.update("update loan set due_date = ? where id = ?", in(8), loanId);
		jdbc.update("update loan set requested_at = ? where id = ?", Timestamp.from(Instant.now().minusSeconds(40 * 86400L)), lees);
		turns.moveAllOn();
		assertThat(List.of(statusOf(kims), statusOf(lees), statusOf(fine)))
			.containsExactly(LoanStatus.TAKEN, LoanStatus.TAKEN, LoanStatus.REQUESTED);
		assertThat(entries()).isEqualTo(2);
		told("kim");
		assertThat(page(lee, "/loans")).as("only here: it is old news").contains("Someone else got it");
		turns.moveAllOn();
		noMail();
	}

	@Test
	void aThingThatIsJustLateClosesNoRequest() {
		Long lees = ask(lee, catan, 6, 9);
		jdbc.update("update loan set due_date = ? where id = ?", in(-1), loanId);
		jdbc.update("update loan set start_date = ? where id = ?", today, lees);
		turns.moveAllOn();
		assertThat(statusOf(lees)).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void theDatabaseKeepsTheEntriesInOrder() throws Exception {
		join(kim);
		assertThatThrownByUpdate("insert into waiting (item_id, user_id, since) select item_id, user_id, since from waiting");
		assertThatThrownByUpdate("update waiting set told_at = current_timestamp");
		assertThatThrownByUpdate("update waiting set start_date = current_date");
	}

	private void assertThatThrownByUpdate(String sql) {
		org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbc.update(sql)).as(sql)
			.isInstanceOf(DataIntegrityViolationException.class);
	}
}
