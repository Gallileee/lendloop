package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import jakarta.mail.SendFailedException;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.support.TransactionTemplate;

// Zuzana borrowed Alex's drill, gave it back and deleted her account: Alex keeps the loan, and
// nothing in it says it was Zuzana.
@ExtendWith(OutputCaptureExtension.class)
class DeletedBorrowerTests extends WebTest {

	private static final String PASSWORD = "zuzanas password 1";

	@MockitoBean
	JavaMailSender mailSender;

	@Autowired
	AppUserRepository users;

	@Autowired
	PasswordEncoder passwordEncoder;

	@Autowired
	ItemRepository items;

	@Autowired
	LoanRepository loans;

	@Autowired
	LoanService loanService;

	@Autowired
	LoanReminderJob reminders;

	@Autowired
	GroupService groupService;

	@Autowired
	AccountDeletionService accountDeletion;

	@Autowired
	TransactionTemplate transactions;

	AppUser alex;
	AppUser zuzana;
	Item drill;
	AppGroup flat;
	final List<String> sentTo = new CopyOnWriteArrayList<>();

	@BeforeEach
	void setUp() {
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}x"));
		zuzana = new AppUser("zuzana@example.com", "Zuzana", passwordEncoder.encode(PASSWORD));
		zuzana.markEmailVerified(Instant.now());
		zuzana = users.save(zuzana);
		GroupForm form = new GroupForm();
		form.setName("Flat 4B");
		flat = groupService.create(alex.getId(), form);
		groupService.join(flat.getInviteToken(), zuzana.getId());
		drill = items.save(new Item(alex, "Cordless drill", null, Category.TOOL, true));
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	private Loan borrow() {
		Loan loan = loanService.request(drill.getId(), zuzana.getId(), "Zuzana here, for my new flat");
		loanService.approve(loan.getId(), alex.getId(), LocalDate.now().plusDays(7));
		return loan;
	}

	private Loan borrowAndReturn() {
		Loan loan = borrow();
		loanService.markReturned(loan.getId(), alex.getId());
		return loan;
	}

	private void zuzanaDeletesHerAccount() throws Exception {
		mvc.perform(post("/settings/delete").with(as(zuzana)).with(csrf()).param("currentPassword", PASSWORD))
			.andExpect(redirectedUrl("/login?deleted"));
		assertThat(users.existsById(zuzana.getId())).isFalse();
	}

	@Test
	void theOwnerKeepsTheReturnedLoanWithoutTheName() throws Exception {
		borrowAndReturn();

		zuzanaDeletesHerAccount();

		mvc.perform(get("/loans").with(as(alex)))
			.andExpect(status().isOk())
			.andExpect(content().string(containsString("Cordless drill")))
			.andExpect(content().string(containsString("to a deleted account")))
			.andExpect(content().string(not(containsString("Zuzana"))));
		mvc.perform(get("/loans").with(as(alex)).header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("komu: smazaný účet")));
		// The other pages that show who has or had something.
		for (String page : List.of("/items", "/groups", "/settings")) {
			mvc.perform(get(page).with(as(alex)))
				.andExpect(status().isOk())
				.andExpect(content().string(not(containsString("Zuzana"))));
		}
	}

	// Every column is looked at, also ones added later: a new one fails here until someone decides
	// whether it may stay.
	@Test
	void noColumnOfTheKeptLoanSaysWhoItWas() throws Exception {
		Loan loan = borrow();
		loans.recordReminder(loan.getId(), LocalDate.now());
		loans.recordOwnerEmailed(loan.getId(), Instant.now());
		loanService.markReturned(loan.getId(), alex.getId());

		zuzanaDeletesHerAccount();

		Map<String, Object> row = jdbc.queryForMap("select * from loan where id = ?", loan.getId());
		assertThat(row.entrySet().stream().filter(column -> column.getValue() != null).map(Map.Entry::getKey))
			.containsExactlyInAnyOrder("id", "item_id", "status", "due_date", "requested_at", "decided_at",
					"returned_at", "borrower_deleted");
		assertThat(row).containsEntry("borrower_deleted", true).containsEntry("status", "RETURNED");
	}

	// A time to the microsecond could be matched with an email or a server log. The history shows
	// days, so days are what stays, and the day of asking goes: it isn't shown at all.
	@Test
	void onlyTheDaysTheHistoryShowsAreKept() throws Exception {
		Loan loan = new Loan(drill, zuzana, null, dayTime("2026-03-01T08:15:30.123456"));
		loan.approve(LocalDate.of(2026, 3, 10), dayTime("2026-03-02T23:59:59.654321"));
		loan.markReturned(dayTime("2026-03-11T00:00:01.987654"));
		loans.save(loan);

		zuzanaDeletesHerAccount();

		Loan kept = loans.findById(loan.getId()).orElseThrow();
		assertThat(kept.getDecidedAt()).isEqualTo(dayTime("2026-03-02T00:00:00"));
		assertThat(kept.getReturnedAt()).isEqualTo(dayTime("2026-03-11T00:00:00"));
		assertThat(kept.getRequestedAt()).as("no trace of the day of asking").isEqualTo(kept.getDecidedAt());
		mvc.perform(get("/items/{id}/history", drill.getId()).with(as(alex)))
			.andExpect(content().string(containsString("2 Mar 2026 – 11 Mar 2026")))
			.andExpect(content().string(containsString("Returned 1 day late")));
	}

	private static Instant dayTime(String local) {
		return LocalDateTime.parse(local).atZone(ZoneId.systemDefault()).toInstant();
	}

	@Test
	void onlyReturnedLoansAreKept() throws Exception {
		Loan returned = borrowAndReturn();
		Loan declined = loanService.request(drill.getId(), zuzana.getId(), "again?");
		loanService.decline(declined.getId(), alex.getId());
		Loan withdrawn = loanService.request(drill.getId(), zuzana.getId(), "and now?");
		loanService.cancel(withdrawn.getId(), zuzana.getId());
		loanService.request(drill.getId(), zuzana.getId(), "please");
		Item tent = items.save(new Item(zuzana, "Tent", null, Category.OUTDOOR, true));
		Loan ofHerTent = loanService.request(tent.getId(), alex.getId(), null);
		loanService.approve(ofHerTent.getId(), zuzana.getId(), LocalDate.now().plusDays(7));
		loanService.markReturned(ofHerTent.getId(), zuzana.getId());

		zuzanaDeletesHerAccount();

		assertThat(loans.findAll()).extracting(Loan::getId).containsExactly(returned.getId());
	}

	@Test
	void otherPeoplesLoansAreUntouched() throws Exception {
		borrowAndReturn();
		AppUser kim = users.save(new AppUser("kim@example.com", "Kim", "{noop}x"));
		Loan kims = new Loan(drill, kim, "Kim's note", Instant.now());
		kims.approve(LocalDate.now(), Instant.now());
		kims.markReturned(Instant.now());
		loans.save(kims);
		Loan grannys = Loan.toOutsider(drill, "Granny", LocalDate.now(), Instant.now());
		grannys.markReturned(Instant.now());
		loans.save(grannys);

		zuzanaDeletesHerAccount();

		mvc.perform(get("/loans").with(as(alex)))
			.andExpect(content().string(containsString("to Kim")))
			.andExpect(content().string(containsString("to Granny")))
			.andExpect(content().string(containsString("to a deleted account")));
		assertThat(loans.findById(kims.getId()).orElseThrow().getMessage()).isEqualTo("Kim's note");
	}

	// The kept loan has no borrower to compare with, nor has a loan to someone outside the app.
	@Test
	void withdrawingALoanWithoutABorrowerIsNotFound() throws Exception {
		Loan kept = borrowAndReturn();
		zuzanaDeletesHerAccount();
		Loan outside = loans.save(Loan.toOutsider(drill, "Granny", LocalDate.now(), Instant.now()));

		for (Loan loan : List.of(kept, outside)) {
			mvc.perform(post("/loans/{id}/cancel", loan.getId()).with(as(alex)).with(csrf()))
				.andExpect(status().isNotFound());
		}
	}

	@Test
	void aKeptLoanIsNotTreatedAsAPersonOutsideTheApp() throws Exception {
		borrowAndReturn();
		zuzanaDeletesHerAccount();

		assertThat(loans.findAll()).singleElement().satisfies(loan -> {
			assertThat(loan.isBorrowerDeleted()).isTrue();
			assertThat(loan.isOutsideApp()).isFalse();
		});
		assertThat(loanService.outsiderNamesOf(alex.getId())).isEmpty();
	}

	// Log lines outlive the account. One with a loan's id and the borrower's address or user id
	// would say who a kept loan belonged to.
	@Test
	void failedEmailsDontLogWhoTheLoanIsWith(CapturedOutput log) {
		// A quoted address, as RFC 5321 allows, and one in the cause.
		doThrow(new MailSendException("422 bad address \"zuzana novak\"@example.com",
				new SendFailedException("550 no mailbox <zuzana@example.com>"))).when(mailSender)
			.send(any(MimeMessage.class));

		Loan loan = borrow();
		reminders.sendReminders(LocalDate.now().plusDays(6));

		assertThat(log.getAll().lines().filter(line -> line.contains("loan " + loan.getId()))).hasSize(2)
			.allSatisfy(line -> assertThat(line).contains("MailSendException, SendFailedException")
				.doesNotContain("user " + zuzana.getId()));
		assertThat(log.getAll()).doesNotContain("zuzana", "example.com");
	}

	// The owner answers in the moment the borrower's account is being deleted: a plain message, not
	// an error page or "Lent". The same for the borrower pressing Delete twice.
	@Test
	void answeringWhileTheAccountIsBeingDeletedSaysTheRequestIsGone() throws Exception {
		for (String action : List.of("approve", "decline")) {
			if (!users.existsById(zuzana.getId())) {
				zuzana = users.save(new AppUser("zuzana@example.com", "Zuzana", passwordEncoder.encode(PASSWORD)));
				groupService.join(flat.getInviteToken(), zuzana.getId());
			}
			Loan request = loanService.request(drill.getId(), zuzana.getId(), null);
			ExecutorService thread = Executors.newSingleThreadExecutor();
			try {
				Future<ResultActions> answer = transactions.execute(status -> {
					accountDeletion.delete(zuzana.getId(), PASSWORD, "192.0.2.1");
					Future<ResultActions> running = thread.submit(() -> mvc.perform(
							post("/loans/{id}/" + action, request.getId()).with(as(alex)).with(csrf())
								.param("dueDate", LocalDate.now().plusDays(7).toString())));
					Instant giveUp = Instant.now().plusSeconds(10);
					while (!running.isDone() && Instant.now().isBefore(giveUp) && jdbc.queryForObject(
							"select count(*) from information_schema.sessions where blocker_id is not null",
							Integer.class) == 0) {
						Thread.onSpinWait();
					}
					return running;
				});
				answer.get(10, TimeUnit.SECONDS)
					.andExpect(redirectedUrl("/loans"))
					.andExpect(flash().attribute("error", containsString("This request no longer exists.")))
					.andExpect(flash().attribute("message", nullValue()));
			}
			finally {
				thread.shutdownNow();
			}
		}
		assertThat(accountDeletion.delete(zuzana.getId(), PASSWORD, "192.0.2.1"))
			.isEqualTo(AccountDeletionService.Result.DELETED);
	}

	// What happens while the mail server is busy with the first email whose recipient this is.
	private void duringTheEmailTo(String address, Runnable event) {
		AtomicBoolean done = new AtomicBoolean();
		doAnswer(invocation -> {
			MimeMessage mail = invocation.getArgument(0);
			sentTo.add(mail.getAllRecipients()[0].toString());
			if (mail.getAllRecipients()[0].toString().equals(address) && done.compareAndSet(false, true)) {
				event.run();
			}
			return null;
		}).when(mailSender).send(any(MimeMessage.class));
	}

	private void returnAndDelete(Loan loan) {
		loanService.markReturned(loan.getId(), alex.getId());
		assertThat(accountDeletion.delete(zuzana.getId(), PASSWORD, "192.0.2.1"))
			.isEqualTo(AccountDeletionService.Result.DELETED);
	}

	private AppUser confirmed(String name) {
		AppUser user = new AppUser(name.toLowerCase() + "@example.com", name, "{noop}x");
		user.markEmailVerified(Instant.now());
		return users.save(user);
	}

	@Test
	void aReminderRunDoesntEmailSomeoneWhoLeftWhileItWasSending() {
		alex.markEmailVerified(Instant.now());
		users.save(alex);
		Item tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
		Loan kims = new Loan(tent, confirmed("Kim"), null, Instant.now());
		kims.approve(LocalDate.now().plusDays(1), Instant.now());
		loans.save(kims);
		Loan zuzanas = borrow();
		duringTheEmailTo("kim@example.com", () -> returnAndDelete(zuzanas));

		reminders.sendReminders(LocalDate.now().plusDays(8));

		assertThat(sentTo).as("Kim's reminder and Alex's notice about Kim").containsExactly("kim@example.com", "alex@example.com");
		assertThat(jdbc.queryForMap("select * from loan where id = ?", zuzanas.getId()).get("last_reminder_on")).isNull();
	}

	@Test
	void theOwnerIsntToldAboutSomeoneWhoLeftDuringTheirOwnReminder() {
		alex.markEmailVerified(Instant.now());
		users.save(alex);
		Loan zuzanas = borrow();
		duringTheEmailTo("zuzana@example.com", () -> returnAndDelete(zuzanas));

		reminders.sendReminders(LocalDate.now().plusDays(8));

		assertThat(sentTo).containsExactly("zuzana@example.com");
		assertThat(jdbc.queryForMap("select * from loan where id = ?", zuzanas.getId()).get("last_reminder_on")).isNull();
	}

	@Test
	void aLapseEmailDoesntGoToSomeoneWhoLeftWhileTheOthersWereSent() throws Exception {
		AppUser petr = confirmed("Petr");
		groupService.join(flat.getInviteToken(), petr.getId());
		loanService.request(drill.getId(), petr.getId(), null);
		loanService.request(drill.getId(), zuzana.getId(), null);
		duringTheEmailTo("petr@example.com",
				() -> accountDeletion.delete(zuzana.getId(), PASSWORD, "192.0.2.1"));

		groupService.delete(flat.getId(), alex.getId(), "Flat 4B");

		assertThat(sentTo).containsExactly("petr@example.com");
	}

	@Test
	void settingsSaysWhatStays() throws Exception {
		mvc.perform(get("/settings").with(as(zuzana)))
			.andExpect(content().string(containsString("stay in their owner&#39;s history as lent to a deleted account")));
		mvc.perform(get("/settings").with(as(zuzana)).header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("zůstanou v historii vlastníka jako půjčené smazanému účtu")));
	}
}
