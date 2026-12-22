package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.loan.LoanReminderTests.Sent;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.user.EmailList;
import io.github.gallileee.lendloop.web.LanguageResolver;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;

// Who hears by email about the open requests that disappear with a deleted account, and what the
// email says. Alex owns "Flat 4B" with Sam and Kim in it; Alex owns Catan, Sam owns a tent. Sam is
// the one who deletes their account.
//
// These emails go out on a background thread. With one thread, tasks run in order, so sent() can
// wait for everything before it by queueing a task of its own.
@TestPropertySource(properties = "spring.task.execution.pool.core-size=1")
class DeletedAccountEmailTests extends WebTest {

	private static final Instant CONFIRMED = Instant.parse("2026-11-01T12:00:00Z");

	@MockitoBean
	JavaMailSender mailSender;

	@Autowired
	AsyncTaskExecutor applicationTaskExecutor;

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	LoanRepository loans;

	@Autowired
	LoanService loanService;

	@Autowired
	GroupService groupService;

	@Autowired
	DeletedAccountRequests openRequests;

	@Autowired
	TransactionTemplate transactions;

	AppUser alex;
	AppUser sam;
	AppUser kim;
	Item catan;
	Item tent;

	@BeforeEach
	void setUp() {
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		alex = users.save(confirmed(new AppUser("alex@example.com", "Alex", "{noop}x")));
		sam = users.save(confirmed(new AppUser("sam.private@example.com", "Sam", "{noop}x")));
		kim = users.save(confirmed(new AppUser("kim@example.com", "Kim", "{noop}x")));
		GroupForm form = new GroupForm();
		form.setName("Flat 4B");
		AppGroup flat = groupService.create(alex.getId(), form);
		groupService.join(flat.getInviteToken(), sam.getId());
		groupService.join(flat.getInviteToken(), kim.getId());
		catan = item(alex, "Catan");
		tent = item(sam, "Two-person tent");
	}

	private static AppUser confirmed(AppUser user) {
		user.markEmailVerified(CONFIRMED);
		return user;
	}

	private Item item(AppUser owner, String name) {
		return items.save(new Item(owner, name, null, Category.OTHER, true));
	}

	private void change(AppUser user, Consumer<AppUser> change) {
		AppUser saved = users.findById(user.getId()).orElseThrow();
		change.accept(saved);
		users.save(saved);
	}

	// Asks for the item and forgets the request email, so each test sees only what the deletion sends.
	private Loan ask(AppUser who, Item item) throws Exception {
		Loan loan = loanService.request(item.getId(), who.getId(), "Call me on 777 123 456");
		sent();
		return loan;
	}

	private ResultActions deleteSam(String password) throws Exception {
		return mvc.perform(post("/settings/delete").with(user(AppUserDetails.from(sam))).with(csrf())
			.param("currentPassword", password));
	}

	private void deleteSam() throws Exception {
		deleteSam("x").andExpect(redirectedUrl("/login?deleted")).andExpect(unauthenticated());
		assertThat(users.findById(sam.getId())).isEmpty();
	}

	// Every email handed to the mail server since the last call, then forgets them.
	private List<Sent> sent() throws Exception {
		applicationTaskExecutor.submit(() -> {
		}).get(10, TimeUnit.SECONDS);
		List<Sent> mails = mockingDetails(mailSender).getInvocations().stream()
			.filter(i -> i.getMethod().getName().equals("send"))
			.map(i -> new Sent(i.getArgument(0, MimeMessage.class)))
			.toList();
		clearInvocations(mailSender);
		return mails;
	}

	private Sent onlyMailTo(String address) throws Exception {
		List<Sent> mails = sent();
		assertThat(mails).hasSize(1);
		assertThat(mails.get(0).getTo()).containsExactly(address);
		return mails.get(0);
	}

	@Test
	void theOwnerHearsThatTheBorrowerIsGone() throws Exception {
		ask(sam, catan);

		deleteSam();

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("Sam's request for “Catan” was closed");
		assertThat(mail.getText()).startsWith("Hi Alex,")
			.contains("Sam is no longer on Lendloop, so the request for “Catan” was closed."
					+ " You don't need to set it aside.")
			.containsPattern("user=" + alex.getId() + "&list=REQUESTS&sig=");
	}

	@Test
	void theBorrowerHearsThatTheOwnerIsGone() throws Exception {
		ask(kim, tent);

		deleteSam();

		Sent mail = onlyMailTo("kim@example.com");
		assertThat(mail.getSubject()).isEqualTo("Your request for “Two-person tent” was closed");
		assertThat(mail.getText()).startsWith("Hi Kim,")
			.contains("Sam is no longer on Lendloop, so your request for “Two-person tent” was closed."
					+ " You may find something similar in your groups.")
			.containsPattern("user=" + kim.getId() + "&list=REQUESTS&sig=");
	}

	// They asked to be erased: nothing beyond the name and the item the recipient already had.
	@Test
	void theEmailsDontCarryTheAddressOrTheMessageOfThePersonWhoLeft() throws Exception {
		ask(sam, catan);
		ask(kim, tent);

		deleteSam();

		assertThat(sent()).hasSize(2).allSatisfy(mail -> assertThat(mail.getSubject() + mail.getText())
			.doesNotContain("sam.private").doesNotContain("777 123 456").doesNotContain("user=" + sam.getId() + "&"));
	}

	@Test
	void severalRequestsMakeOneEmailWithTheAdviceForEachRole() throws Exception {
		ask(sam, catan);
		ask(alex, tent);

		deleteSam();

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 borrow requests were closed");
		assertThat(mail.getText())
			.contains("These borrow requests were closed, because Sam is no longer on Lendloop:\n\n"
					+ "- Sam's request for “Catan”\n"
					+ "- Your request to Sam for “Two-person tent”\n\n"
					+ "You don't need to set aside what was asked for."
					+ " You may find something similar in your groups.\n\n")
			.doesNotContain("share a group").doesNotContain("directly");
	}

	@Test
	void theEmailsAreInTheRecipientsLanguage() throws Exception {
		change(alex, a -> a.changeLanguage(LanguageResolver.CZECH));
		change(kim, k -> k.changeLanguage(LanguageResolver.CZECH));
		ask(sam, catan);
		ask(kim, tent);

		deleteSam();

		List<Sent> mails = sent();
		assertThat(mails).extracting(m -> m.getTo()[0]).containsExactly("alex@example.com", "kim@example.com");
		assertThat(mails.get(0).getSubject()).isEqualTo("Žádost uzavřena: „Catan“ (Sam)");
		assertThat(mails.get(0).getText()).contains("Žádost o „Catan“ byla uzavřena, protože Sam už není na Lendloopu."
			+ " Nemusíte to nikomu chystat.");
		assertThat(mails.get(1).getSubject()).isEqualTo("Žádost uzavřena: „Two-person tent“ (Sam)");
		assertThat(mails.get(1).getText()).contains("Vaše žádost o „Two-person tent“ byla uzavřena, protože Sam už"
				+ " není na Lendloopu. Možná najdete něco podobného ve svých skupinách.");
	}

	@Test
	void severalRequestsInCzech() throws Exception {
		change(alex, a -> a.changeLanguage(LanguageResolver.CZECH));
		ask(sam, catan);
		ask(alex, tent);

		deleteSam();

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 žádosti o půjčení byly uzavřeny");
		assertThat(mail.getText()).contains("Tyto žádosti o půjčení byly uzavřeny, protože Sam už není na Lendloopu:\n\n"
				+ "- Žádost o „Catan“ (Sam)\n"
				+ "- Vaše žádost o „Two-person tent“ (půjčuje Sam)\n\n"
				+ "Nemusíte nic nikomu chystat. Možná najdete něco podobného ve svých skupinách.");
	}

	@Test
	void onlyOpenRequestsWithThatPersonAreAnnounced() throws Exception {
		loanService.cancel(ask(sam, catan).getId(), sam.getId());
		loanService.decline(ask(kim, tent).getId(), sam.getId());
		Loan returned = ask(alex, tent);
		loanService.approve(returned.getId(), sam.getId(), LocalDate.now().plusDays(7));
		loanService.markReturned(returned.getId(), sam.getId());
		Loan others = ask(kim, catan);
		sent();

		deleteSam();

		assertThat(sent()).isEmpty();
		assertThat(loans.findById(others.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void theUsualRulesDecideWhoIsEmailed() throws Exception {
		// Alex wasn't emailed about the request, Kim turned these emails off.
		change(alex, a -> a.turnOff(EmailList.REQUESTS));
		ask(sam, catan);
		change(alex, a -> a.changeNotifyRequests(true));
		ask(kim, tent);
		change(kim, k -> k.turnOff(EmailList.REQUESTS));

		deleteSam();

		assertThat(sent()).isEmpty();
	}

	@Test
	void aRefusedDeletionSendsNothing() throws Exception {
		Loan request = ask(sam, catan);

		deleteSam("not the password").andExpect(status().isOk());
		assertThat(sent()).isEmpty();

		Loan lent = ask(kim, tent);
		loanService.approve(lent.getId(), sam.getId(), LocalDate.now().plusDays(7));
		sent();
		deleteSam("x").andExpect(status().isOk());

		assertThat(sent()).isEmpty();
		assertThat(users.findById(sam.getId())).isPresent();
		assertThat(loans.findById(request.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void aDeletionThatIsRolledBackSendsNothing() throws Exception {
		ask(sam, catan);

		transactions.executeWithoutResult(transaction -> {
			openRequests.accountIsBeingDeleted(sam.getId());
			users.deleteAccount(sam.getId());
			transaction.setRollbackOnly();
		});

		assertThat(sent()).isEmpty();
		assertThat(users.findById(sam.getId())).isPresent();
	}

	@Test
	void aFailureForOnePersonNeitherUndoesTheDeletionNorStopsTheNext() throws Exception {
		ask(sam, catan);
		ask(kim, tent);
		// Not only a MailException: nothing here may be lost to an unexpected error either.
		doThrow(new MailSendException("connection refused")).doThrow(new IllegalStateException("bug")).doNothing()
			.when(mailSender).send(any(MimeMessage.class));
		AppUser lee = users.save(confirmed(new AppUser("lee@example.com", "Lee", "{noop}x")));
		loans.save(new Loan(tent, lee, null, CONFIRMED));

		deleteSam();

		assertThat(sent()).extracting(m -> m.getTo()[0])
			.containsExactly("alex@example.com", "kim@example.com", "lee@example.com");
	}

	@Test
	@Timeout(30)
	void aMailServerThatHangsDoesntHoldUpTheDeletion() throws Exception {
		ask(sam, catan);
		CountDownLatch serverAnswers = new CountDownLatch(1);
		AtomicBoolean sendingEnded = new AtomicBoolean();
		doAnswer(invocation -> {
			serverAnswers.await(10, TimeUnit.SECONDS);
			sendingEnded.set(true);
			return null;
		}).when(mailSender).send(any(MimeMessage.class));
		try {
			deleteSam();
			assertThat(sendingEnded).as("the page answered before the mail server did").isFalse();
		}
		finally {
			serverAnswers.countDown();
		}
		onlyMailTo("alex@example.com");
	}
}
