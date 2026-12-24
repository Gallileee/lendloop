package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.loan.LoanReminderTests.Sent;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mail.MailSendException;

// "Tell me when it's back" on a group's page.
class ReturnWatchTests extends LoanFriends {

	AppUser lee;

	@BeforeEach
	void leeIsInTheGroupToo() {
		lee = person("Lee");
		groupService.join(flat.getInviteToken(), lee.getId());
	}

	private void watch(AppUser who) throws Exception {
		send(who, "/loans/watch", "itemId", catan.getId(), "groupId", flat.getId())
			.andExpect(flash().attribute("message", "We'll email you when “Catan” is back."));
	}

	private void refused(AppUser who, Item item, String because) throws Exception {
		send(who, "/loans/watch", "itemId", item.getId()).andExpect(flash().attribute("error", because));
	}

	private void giveBack() throws Exception {
		send(alex, "/loans/" + loanId + "/return").andExpect(flash().attributeExists("message"));
	}

	private long entries() {
		return jdbc.queryForObject("select count(*) from return_watch", Long.class);
	}

	@Test
	void everyoneWaitingIsToldOnceInTheOrderTheyAsked() throws Exception {
		watch(lee);
		watch(kim);
		watch(lee);
		assertThat(entries()).as("asking twice is one entry").isEqualTo(2);
		String group = page(kim, "/groups/" + flat.getId());
		assertThat(group).contains("We&#39;ll tell you when it&#39;s back");

		giveBack();
		assertThat(entries()).isZero();
		var sent = mails(2);
		assertThat(sent).extracting(mail -> mail.getTo()[0]).containsExactly("lee@example.com", "kim@example.com");
		Sent mail = sent.get(1);
		assertThat(mail.getSubject()).isEqualTo("“Catan” is back");
		assertThat(mail.getText()).contains("“Catan” from Alex is back").contains("https://lendloop.test/groups")
			.contains("/unsubscribe")
			.doesNotContain("Sam").doesNotContain("Lee");

		// A second click, and the next loan, tell nobody.
		send(alex, "/loans/" + loanId + "/return").andExpect(flash().attributeExists("error"));
		loanId = loanService.lendToOutsider(catan.getId(), alex.getId(), "Grandma", due).getId();
		giveBack();
		noMail();
	}

	@Test
	void theButtonIsOnlyThereForOthersThingsThatAreOut() throws Exception {
		String button = "Tell me when it&#39;s back";
		String path = "/groups/" + flat.getId();
		assertThat(page(kim, path)).contains(button);
		assertThat(page(sam, path)).doesNotContain(button);
		assertThat(page(alex, path)).doesNotContain(button);
		giveBack();
		assertThat(page(kim, path)).doesNotContain(button);
	}

	@Test
	void nobodySeesWhoIsWaiting() throws Exception {
		String groupBefore = page(alex, "/loans").replaceAll("name=\"_csrf\"[^>]*", "");
		watch(kim);
		assertThat(page(alex, "/loans").replaceAll("name=\"_csrf\"[^>]*", "")).isEqualTo(groupBefore);
		assertThat(page(lee, "/groups/" + flat.getId())).contains("Tell me when it&#39;s back");
		noMail();
	}

	@Test
	void onlyThingsOfOthersInMyGroupsThatAreOutCanBeWatched() throws Exception {
		AppUser stranger = person("Stranger");
		String missing = "That item doesn't exist.";
		refused(stranger, catan, missing);
		refused(alex, catan, "That's your own item.");
		refused(sam, catan, "You have it right now.");
		refused(kim, items.save(new Item(alex, "Drill", null, Category.TOOL, true)),
				"It's back already. You can ask to borrow it.");
		Item secret = items.save(new Item(alex, "Diary", null, Category.OTHER, false));
		loanService.lendToOutsider(secret.getId(), alex.getId(), "Grandma", due);
		refused(kim, secret, missing);
		send(kim, "/loans/watch", "itemId", 999999).andExpect(flash().attribute("error", missing));
		assertThat(entries()).isZero();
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
	void unsubscribingLaterStopsTheEmail() throws Exception {
		watch(kim);
		watch(lee);
		change(kim, user -> user.turnOff(EmailList.REQUESTS));
		// The page doesn't promise it any more either, and still lets her cancel.
		assertThat(page(kim, "/groups/" + flat.getId())).contains("We can&#39;t tell you: request emails are off", "/loans/watch/stop")
			.doesNotContain("\">We&#39;ll tell you when it&#39;s back");
		assertThat(page(lee, "/groups/" + flat.getId())).contains("\">We&#39;ll tell you when it&#39;s back");
		giveBack();
		assertThat(mails(1).get(0).getTo()).containsExactly("lee@example.com");
		assertThat(entries()).isZero();
	}

	@Test
	void theyCanTakeItBackButNotForOthers() throws Exception {
		watch(kim);
		send(lee, "/loans/watch/stop", "itemId", catan.getId(), "groupId", flat.getId());
		assertThat(entries()).isEqualTo(1);
		send(kim, "/loans/watch/stop", "itemId", catan.getId(), "groupId", flat.getId())
			.andExpect(flash().attribute("message", "You won't get an email about it."));
		giveBack();
		noMail();
	}

	@Test
	void leavingTheGroupEndsIt() throws Exception {
		watch(kim);
		watch(lee);
		send(kim, "/groups/" + flat.getId() + "/leave").andExpect(status().is3xxRedirection());
		send(alex, "/groups/" + flat.getId() + "/members/" + lee.getId() + "/remove");
		assertThat(entries()).isZero();
		giveBack();
		noMail();
	}

	@Test
	void itStaysWhileTheyShareAnotherGroupAndEndsWhenThatIsDeleted() throws Exception {
		AppGroup other = group("Climbers", alex, kim);
		watch(kim);
		watch(lee);
		send(kim, "/groups/" + flat.getId() + "/leave");
		assertThat(entries()).isEqualTo(2);
		send(alex, "/groups/" + other.getId() + "/delete", "confirmName", "Climbers");
		assertThat(entries()).as("Lee still shares the flat").isEqualTo(1);
	}

	@Test
	void anItemTakenOffTheShelfEndsIt() throws Exception {
		watch(kim);
		send(alex, "/items/" + catan.getId(), "name", "Catan", "category", "GAME", "available", "true");
		assertThat(entries()).as("a normal edit").isEqualTo(1);
		send(alex, "/items/" + catan.getId(), "name", "Catan", "category", "GAME", "_available", "on");
		assertThat(entries()).isZero();
	}

	@Test
	void aDeletedItemOrAccountTakesItAlong() throws Exception {
		watch(kim);
		watch(lee);
		send(kim, "/settings/delete", "currentPassword", "secret").andExpect(status().is3xxRedirection());
		assertThat(users.existsById(kim.getId())).isFalse();
		assertThat(entries()).isEqualTo(1);
		// The app refuses to delete a thing that is out, so this is the database's own rule.
		jdbc.update("delete from item where id = ?", catan.getId());
		assertThat(entries()).isZero();
	}

	@Test
	void oneFailedEmailDoesntStopTheNext() throws Exception {
		watch(lee);
		watch(kim);
		doThrow(new MailSendException("down")).doNothing().when(mailSender).send(any(MimeMessage.class));
		giveBack();
		assertThat(mails(2)).extracting(mail -> mail.getTo()[0]).containsExactly("lee@example.com", "kim@example.com");
	}
}
