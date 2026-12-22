package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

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
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// New borrow requests in one email a day (RequestDigestJob) for owners who chose it, over HTTP
// like the other request emails, with a mock mail server. The job is called directly.
class RequestDigestTests extends WebTest {

	private static final Instant CONFIRMED = Instant.parse("2026-11-01T12:00:00Z");

	@MockitoBean
	JavaMailSender mailSender;

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemRepository items;

	@Autowired
	LoanRepository loans;

	@Autowired
	GroupService groupService;

	@Autowired
	RequestDigestJob job;

	AppUser alex;
	AppUser sam;
	AppUser kim;
	AppGroup flat;
	Item catan;
	Item drill;

	@BeforeEach
	void setUp() {
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		alex = users.save(confirmed(new AppUser("alex@example.com", "Alex", "{noop}x")));
		sam = users.save(confirmed(new AppUser("sam@example.com", "Sam", "{noop}x")));
		kim = users.save(confirmed(new AppUser("kim@example.com", "Kim", "{noop}x")));
		GroupForm form = new GroupForm();
		form.setName("Flat 4B");
		flat = groupService.create(alex.getId(), form);
		groupService.join(flat.getInviteToken(), sam.getId());
		groupService.join(flat.getInviteToken(), kim.getId());
		catan = items.save(new Item(alex, "Catan", null, Category.GAME, true));
		drill = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		change(alex, user -> user.changeRequestDigest(true));
	}

	private static AppUser confirmed(AppUser user) {
		user.markEmailVerified(CONFIRMED);
		return user;
	}

	private void change(AppUser user, Consumer<AppUser> change) {
		AppUser saved = users.findById(user.getId()).orElseThrow();
		change.accept(saved);
		users.save(saved);
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	private void ask(AppUser who, Item item, String message) throws Exception {
		mvc.perform(post("/loans").with(as(who)).with(csrf())
			.param("itemId", item.getId().toString())
			.param("groupId", flat.getId().toString())
			.param("message", message));
	}

	private Loan loanOf(AppUser borrower, Item item) {
		return loans.findAll().stream()
			.filter(l -> l.getItem().getId().equals(item.getId()) && l.getBorrower().getId().equals(borrower.getId()))
			.findFirst()
			.orElseThrow();
	}

	private void withdraw(AppUser borrower, Item item) throws Exception {
		mvc.perform(post("/loans/{id}/cancel", loanOf(borrower, item).getId()).with(as(borrower)).with(csrf()));
	}

	private List<Sent> sent() {
		ArgumentCaptor<MimeMessage> mail = ArgumentCaptor.forClass(MimeMessage.class);
		verify(mailSender, atLeast(0)).send(mail.capture());
		clearInvocations(mailSender);
		return mail.getAllValues().stream().map(Sent::new).toList();
	}

	private Sent onlyMail() {
		List<Sent> mails = sent();
		assertThat(mails).hasSize(1);
		return mails.get(0);
	}

	private void noMail() {
		verify(mailSender, never()).send(any(MimeMessage.class));
	}

	@Test
	void askingSendsTheOwnerNothingRightAway() throws Exception {
		ask(sam, catan, "For Friday");

		noMail();
		assertThat(loanOf(sam, catan).wasOwnerEmailed()).isFalse();
	}

	@Test
	void theEveningEmailListsEveryOpenRequestWithItsMessage() throws Exception {
		ask(sam, catan, "For Friday's game night");
		ask(kim, drill, "");

		assertThat(job.sendDigests()).isEqualTo(1);

		Sent mail = onlyMail();
		assertThat(mail.getTo()).containsExactly("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 new borrow requests");
		assertThat(mail.getText()).startsWith("Hi Alex,")
			.contains("- Sam would like to borrow “Catan”: “For Friday's game night”\n- Kim would like to borrow “Drill”\n")
			.contains("You can lend them or decline under Loans.")
			.containsPattern("user=" + alex.getId() + "&list=REQUESTS&sig=");
		assertThat(loanOf(sam, catan).wasOwnerEmailed()).isTrue();
		assertThat(loanOf(kim, drill).wasOwnerEmailed()).isTrue();
	}

	@Test
	void oneOpenRequestGetsTheUsualRequestEmail() throws Exception {
		ask(sam, catan, "For Friday's game night");

		job.sendDigests();

		Sent mail = onlyMail();
		assertThat(mail.getSubject()).isEqualTo("Sam would like to borrow “Catan”");
		assertThat(mail.getText()).contains("Their message: “For Friday's game night”");
	}

	@Test
	void theDigestIsInTheOwnersLanguageWithCzechPlurals() throws Exception {
		change(alex, user -> user.changeLanguage(LanguageResolver.CZECH));
		AppUser lou = users.save(confirmed(new AppUser("lou@example.com", "Lou", "{noop}x")));
		groupService.join(flat.getInviteToken(), lou.getId());
		Item tent = items.save(new Item(alex, "Stan", null, Category.OTHER, true));
		ask(sam, catan, "");
		ask(kim, drill, "");

		job.sendDigests();
		assertThat(onlyMail().getSubject()).isEqualTo("2 nové žádosti o půjčení");

		// Five or more take the other form; three more requests from new members make five.
		ask(lou, tent, "");
		Item lamp = items.save(new Item(alex, "Lampa", null, Category.OTHER, true));
		Item saw = items.save(new Item(alex, "Pila", null, Category.TOOL, true));
		ask(lou, lamp, "");
		ask(lou, saw, "");
		ask(sam, drill, "");
		ask(kim, catan, "");
		job.sendDigests();
		Sent mail = onlyMail();
		assertThat(mail.getSubject()).isEqualTo("5 nových žádostí o půjčení");
		assertThat(mail.getText()).contains("- Lou si od vás chce půjčit „Stan“");
	}

	@Test
	void aSecondRunSendsNothingAndALaterRequestComesAlone() throws Exception {
		ask(sam, catan, "");
		ask(kim, drill, "");
		job.sendDigests();
		sent();

		assertThat(job.sendDigests()).isZero();
		noMail();

		ask(kim, catan, "");
		job.sendDigests();
		assertThat(onlyMail().getSubject()).isEqualTo("Kim would like to borrow “Catan”");
	}

	@Test
	void aRequestWithdrawnBeforeTheEveningIsLeftOutAndItsWithdrawalIsSilent() throws Exception {
		ask(sam, catan, "");
		ask(kim, drill, "");
		withdraw(sam, catan);
		noMail();

		job.sendDigests();
		assertThat(onlyMail().getSubject()).isEqualTo("Kim would like to borrow “Drill”");
	}

	@Test
	void aWithdrawalAfterTheDigestEmailsTheOwnerAsBefore() throws Exception {
		ask(sam, catan, "");
		job.sendDigests();
		sent();

		withdraw(sam, catan);

		assertThat(onlyMail().getSubject()).isEqualTo("Sam no longer needs “Catan”");
	}

	@Test
	void anOwnerWhoTurnedRequestEmailsOffOrHasntConfirmedGetsNothing() throws Exception {
		change(alex, user -> user.turnOff(EmailList.REQUESTS));
		ask(sam, catan, "");

		assertThat(job.sendDigests()).isZero();
		noMail();
		assertThat(loanOf(sam, catan).wasOwnerEmailed()).isFalse();

		// Turned back on: the request is still open, so the next digest has it.
		change(alex, user -> user.changeNotifyRequests(true));
		job.sendDigests();
		assertThat(onlyMail().getTo()).containsExactly("alex@example.com");
	}

	@Test
	void aFailedSendIsTriedAgainAndDoesntStopOtherOwners() throws Exception {
		change(kim, user -> user.changeRequestDigest(true));
		Item tent = items.save(new Item(kim, "Tent", null, Category.OTHER, true));
		ask(sam, catan, "");
		ask(sam, tent, "");
		doThrow(new MailSendException("down")).when(mailSender).send(argThat((MimeMessage m) -> new Sent(m).getTo()[0].equals("alex@example.com")));

		assertThat(job.sendDigests()).isEqualTo(1);
		assertThat(sent()).extracting(m -> m.getTo()[0]).containsExactly("alex@example.com", "kim@example.com");
		assertThat(loanOf(sam, catan).wasOwnerEmailed()).isFalse();
		assertThat(loanOf(sam, tent).wasOwnerEmailed()).isTrue();

		reset(mailSender);
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		job.sendDigests();
		assertThat(onlyMail().getTo()).containsExactly("alex@example.com");
	}

	@Test
	void ownersWithoutTheDigestStillGetEachRequestRightAway() throws Exception {
		change(alex, user -> user.changeRequestDigest(false));
		ask(sam, catan, "");

		assertThat(onlyMail().getSubject()).isEqualTo("Sam would like to borrow “Catan”");
		assertThat(job.sendDigests()).isZero();
		noMail();
	}

	@Test
	void aFailedInstantEmailIsntPickedUpByTheDigest() throws Exception {
		change(alex, user -> user.changeRequestDigest(false));
		doThrow(new MailSendException("down")).when(mailSender).send(any(MimeMessage.class));
		ask(sam, catan, "");
		assertThat(loanOf(sam, catan).wasOwnerEmailed()).isFalse();
		reset(mailSender);
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));

		assertThat(job.sendDigests()).isZero();
		noMail();
	}

	// The next owner's requests are looked up only when their turn comes.
	@Test
	void aRequestWithdrawnWhileAnotherOwnersEmailIsSentIsLeftOut() throws Exception {
		change(kim, user -> user.changeRequestDigest(true));
		Item tent = items.save(new Item(kim, "Tent", null, Category.OUTDOOR, true));
		ask(sam, catan, "");
		ask(sam, tent, "");
		doAnswer(invocation -> {
			if (loanOf(sam, tent).getStatus() == LoanStatus.REQUESTED) {
				withdraw(sam, tent);
			}
			return null;
		}).when(mailSender).send(any(MimeMessage.class));

		assertThat(job.sendDigests()).isOne();

		assertThat(onlyMail().getTo()).containsExactly("alex@example.com");
	}
}
