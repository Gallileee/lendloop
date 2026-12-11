package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;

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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// When an open request lapses because its two people no longer share a group (LapsedRequests),
// whoever didn't cause it hears about it by email. Alex owns "Flat 4B" with Sam and Kim in it;
// Alex owns Catan, Sam owns a tent.
class LapseEmailTests extends WebTest {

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

	AppUser alex;
	AppUser sam;
	AppUser kim;
	AppGroup flat;
	Item catan;
	Item tent;

	@BeforeEach
	void setUp() {
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		alex = users.save(confirmed(new AppUser("alex@example.com", "Alex", "{noop}x")));
		sam = users.save(confirmed(new AppUser("sam@example.com", "Sam", "{noop}x")));
		kim = users.save(confirmed(new AppUser("kim@example.com", "Kim", "{noop}x")));
		flat = group(alex, "Flat 4B");
		groupService.join(flat.getInviteToken(), sam.getId());
		groupService.join(flat.getInviteToken(), kim.getId());
		catan = items.save(new Item(alex, "Catan", null, Category.GAME, true));
		tent = items.save(new Item(sam, "Two-person tent", null, Category.OUTDOOR, true));
	}

	private static AppUser confirmed(AppUser user) {
		user.markEmailVerified(CONFIRMED);
		return user;
	}

	private AppGroup group(AppUser owner, String name) {
		GroupForm form = new GroupForm();
		form.setName(name);
		return groupService.create(owner.getId(), form);
	}

	private void change(AppUser user, Consumer<AppUser> change) {
		AppUser saved = users.findById(user.getId()).orElseThrow();
		change.accept(saved);
		users.save(saved);
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	// Asks for the item and forgets the request email, so each test sees only what the lapse sends.
	private Loan ask(AppUser who, Item item) throws Exception {
		mvc.perform(post("/loans").with(as(who)).with(csrf())
			.param("itemId", item.getId().toString())
			.param("groupId", flat.getId().toString())
			.param("message", ""));
		sent();
		return loans.findAll().stream()
			.filter(l -> l.getItem().getId().equals(item.getId()) && l.getStatus() == LoanStatus.REQUESTED)
			.findFirst()
			.orElseThrow();
	}

	private ResultActions leave(AppUser who) throws Exception {
		return mvc.perform(post("/groups/{id}/leave", flat.getId()).with(as(who)).with(csrf()));
	}

	private ResultActions remove(AppUser who) throws Exception {
		return mvc.perform(
				post("/groups/{id}/members/{userId}/remove", flat.getId(), who.getId()).with(as(alex)).with(csrf()));
	}

	private ResultActions deleteFlat() throws Exception {
		return mvc.perform(post("/groups/{id}/delete", flat.getId()).with(as(alex)).with(csrf())
			.param("confirmName", "Flat 4B"));
	}

	// Every email sent since the last call, then forgets them.
	private List<Sent> sent() {
		if (mockingDetails(mailSender).getInvocations().stream()
			.noneMatch(i -> i.getMethod().getName().equals("send"))) {
			clearInvocations(mailSender);
			return List.of();
		}
		ArgumentCaptor<MimeMessage> mail = ArgumentCaptor.forClass(MimeMessage.class);
		verify(mailSender, atLeast(1)).send(mail.capture());
		clearInvocations(mailSender);
		return mail.getAllValues().stream().map(Sent::new).toList();
	}

	private Sent onlyMailTo(String address) {
		List<Sent> mails = sent();
		assertThat(mails).hasSize(1);
		assertThat(mails.get(0).getTo()).containsExactly(address);
		return mails.get(0);
	}

	private LoanStatus statusOf(Loan loan) {
		return loans.findById(loan.getId()).orElseThrow().getStatus();
	}

	@Test
	void theOwnerHearsWhenTheBorrowerLeaves() throws Exception {
		Loan request = ask(sam, catan);

		leave(sam).andExpect(flash().attributeExists("message"));

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("Sam's request for “Catan” was closed");
		assertThat(mail.getText()).startsWith("Hi Alex,")
			.contains("You and Sam no longer share a group, so Sam's request for “Catan” was closed."
					+ " You don't need to set it aside.")
			.containsPattern("user=" + alex.getId() + "&list=REQUESTS&sig=");
		assertThat(statusOf(request)).isEqualTo(LoanStatus.LAPSED);
	}

	@Test
	void theBorrowerHearsWhenTheOwnerRemovesThemAndTheOwnerHearsNothing() throws Exception {
		ask(sam, catan);

		remove(sam);

		Sent mail = onlyMailTo("sam@example.com");
		assertThat(mail.getSubject()).isEqualTo("Your request for “Catan” was closed");
		assertThat(mail.getText()).startsWith("Hi Sam,")
			.contains("You and Alex no longer share a group, so your request for “Catan” was closed."
					+ " If you still need it, ask Alex directly.");
	}

	@Test
	void whenSomeoneElseRemovesAMemberBothPeopleOnTheRequestHear() throws Exception {
		ask(kim, tent);

		remove(sam);

		assertThat(sent()).extracting(m -> m.getTo()[0], Sent::getSubject)
			.containsExactlyInAnyOrder(
					tuple("kim@example.com", "Your request for “Two-person tent” was closed"),
					tuple("sam@example.com", "Kim's request for “Two-person tent” was closed"));
	}

	@Test
	void deletingTheGroupEmailsOnlyThePeopleWhoDidntDeleteIt() throws Exception {
		ask(sam, catan);
		ask(alex, tent);

		deleteFlat().andExpect(flash().attributeExists("message"));

		// Sam is the borrower on one request and the owner on the other: one email with both.
		Sent mail = onlyMailTo("sam@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 borrow requests were closed");
		assertThat(mail.getText()).startsWith("Hi Sam,")
			.contains("These borrow requests were closed, because you and the other person no longer share a group:\n\n"
					+ "- Your request to Alex for “Catan”\n"
					+ "- Alex's request for “Two-person tent”\n\n"
					+ "You don't need to set aside what was asked for. If you still need something, ask its owner directly.")
			.containsPattern("user=" + sam.getId() + "&list=REQUESTS&sig=");
	}

	@Test
	void anOwnerWhoWasntEmailedAboutTheRequestHearsNothing() throws Exception {
		change(alex, a -> a.turnOff(EmailList.REQUESTS));
		ask(sam, catan);
		change(alex, a -> a.changeNotifyRequests(true));

		leave(sam);

		assertThat(sent()).isEmpty();
	}

	@Test
	void aBorrowerWhoTurnedTheseOffHearsNothing() throws Exception {
		ask(sam, catan);
		change(sam, s -> s.turnOff(EmailList.REQUESTS));

		remove(sam);

		assertThat(sent()).isEmpty();
	}

	@Test
	void peopleWhoStillShareAGroupKeepTheRequestAndGetNoEmail() throws Exception {
		AppGroup climbing = group(alex, "Climbing");
		groupService.join(climbing.getInviteToken(), sam.getId());
		Loan request = ask(sam, catan);

		leave(sam);

		assertThat(sent()).isEmpty();
		assertThat(statusOf(request)).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void theEmailsAreInTheRecipientsLanguage() throws Exception {
		change(alex, a -> a.changeLanguage(LanguageResolver.CZECH));
		change(kim, k -> k.changeLanguage(LanguageResolver.CZECH));
		ask(sam, catan);
		ask(kim, tent);

		leave(sam);

		List<Sent> mails = sent();
		assertThat(mails).extracting(m -> m.getTo()[0])
			.containsExactlyInAnyOrder("alex@example.com", "kim@example.com");
		Sent toOwner = mails.stream().filter(m -> m.getTo()[0].equals("alex@example.com")).findFirst().orElseThrow();
		assertThat(toOwner.getSubject()).isEqualTo("Žádost uzavřena: „Catan“ (Sam)");
		assertThat(toOwner.getText())
			.contains("Žádost o „Catan“ (Sam) byla uzavřena, protože už nemáte společnou skupinu."
					+ " Nemusíte to nikomu chystat.");
		Sent toBorrower = mails.stream().filter(m -> m.getTo()[0].equals("kim@example.com")).findFirst().orElseThrow();
		assertThat(toBorrower.getSubject()).isEqualTo("Žádost uzavřena: „Two-person tent“ (Sam)");
		assertThat(toBorrower.getText())
			.contains("Vaše žádost o „Two-person tent“ byla uzavřena, protože už nemáte společnou skupinu"
					+ " s tím, kdo to půjčuje (Sam). Pokud to pořád potřebujete, domluvte se přímo.");
	}

	// The digest: one email per person per leave, remove or delete, whatever the number of requests.

	@Test
	void severalRequestsToTheSameOwnerMakeOneEmail() throws Exception {
		Item drill = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		ask(sam, catan);
		ask(sam, drill);

		leave(sam);

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 borrow requests were closed");
		assertThat(mail.getText()).startsWith("Hi Alex,")
			.contains("These borrow requests were closed, because you and the other person no longer share a group:\n\n"
					+ "- Sam's request for “Catan”\n"
					+ "- Sam's request for “Drill”\n\n"
					+ "You don't need to set aside what was asked for.\n\n")
			.doesNotContain("ask its owner directly");
	}

	@Test
	void aBorrowerRemovedWithSeveralRequestsGetsOneEmailWithOnlyTheBorrowersAdvice() throws Exception {
		Item drill = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		ask(sam, catan);
		ask(sam, drill);

		remove(sam);

		Sent mail = onlyMailTo("sam@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 borrow requests were closed");
		assertThat(mail.getText())
			.contains("- Your request to Alex for “Catan”\n"
					+ "- Your request to Alex for “Drill”\n\n"
					+ "If you still need something, ask its owner directly.\n\n")
			.doesNotContain("set aside");
	}

	@Test
	void anOwnerEmailedAboutOnlyOneOfTheRequestsGetsTheSingleRequestEmail() throws Exception {
		Item drill = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		change(alex, a -> a.turnOff(EmailList.REQUESTS));
		ask(sam, catan);
		change(alex, a -> a.changeNotifyRequests(true));
		ask(sam, drill);

		leave(sam);

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("Sam's request for “Drill” was closed");
		assertThat(mail.getText()).contains("You and Sam no longer share a group, so Sam's request for “Drill” was closed.")
			.doesNotContain("Catan");
	}

	@Test
	void aRemovedMembersDigestListsBothRolesAndSkipsWhoTurnedThemOff() throws Exception {
		Item drill = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		Item lantern = items.save(new Item(sam, "Lantern", null, Category.OUTDOOR, true));
		ask(sam, catan);
		ask(sam, drill);
		ask(kim, tent);
		ask(kim, lantern);
		change(kim, k -> k.turnOff(EmailList.REQUESTS));

		remove(sam);

		// Alex removed Sam, so Alex isn't told; Kim turned these off; Sam hears about the two
		// requests to Alex. Kim's requests to Sam closed too, but Sam is the owner there and was
		// emailed about them, so Sam's one email lists all four.
		Sent mail = onlyMailTo("sam@example.com");
		assertThat(mail.getSubject()).isEqualTo("4 borrow requests were closed");
		assertThat(mail.getText())
			.contains("- Your request to Alex for “Catan”\n"
					+ "- Your request to Alex for “Drill”\n"
					+ "- Kim's request for “Two-person tent”\n"
					+ "- Kim's request for “Lantern”\n");
	}

	@Test
	void aRecipientWhoTurnedTheseOffGetsNothingAndTheOtherStillGetsTheirs() throws Exception {
		Item drill = items.save(new Item(alex, "Drill", null, Category.TOOL, true));
		Item lantern = items.save(new Item(sam, "Lantern", null, Category.OUTDOOR, true));
		ask(sam, catan);
		ask(sam, drill);
		ask(kim, tent);
		ask(kim, lantern);
		change(kim, k -> k.turnOff(EmailList.REQUESTS));

		leave(sam);

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 borrow requests were closed");
		assertThat(mail.getText()).doesNotContain("tent").doesNotContain("Lantern");
	}

	@Test
	void theDigestIsInTheRecipientsLanguageWithCzechPlurals() throws Exception {
		change(sam, s -> s.changeLanguage(LanguageResolver.CZECH));
		ask(sam, catan);
		ask(alex, tent);

		deleteFlat();

		Sent mail = onlyMailTo("sam@example.com");
		assertThat(mail.getSubject()).isEqualTo("2 žádosti o půjčení byly uzavřeny");
		assertThat(mail.getText())
			.contains("Tyto žádosti o půjčení byly uzavřeny, protože už nemáte s druhou stranou společnou skupinu:\n\n"
					+ "- Vaše žádost o „Catan“ (půjčuje Alex)\n"
					+ "- Žádost o „Two-person tent“ (Alex)\n\n"
					+ "Nemusíte nic nikomu chystat. Pokud něco z toho pořád potřebujete, domluvte se přímo s tím, kdo to půjčuje.");
	}

	@Test
	void fiveOrMoreRequestsUseTheOtherCzechPlural() throws Exception {
		change(alex, a -> a.changeLanguage(LanguageResolver.CZECH));
		ask(sam, catan);
		for (String name : List.of("Drill", "Ladder", "Saw", "Projector")) {
			ask(sam, items.save(new Item(alex, name, null, Category.TOOL, true)));
		}

		leave(sam);

		Sent mail = onlyMailTo("alex@example.com");
		assertThat(mail.getSubject()).isEqualTo("5 žádostí o půjčení bylo uzavřeno");
		assertThat(mail.getText()).contains("- Žádost o „Catan“ (Sam)\n")
			.contains("- Žádost o „Projector“ (Sam)\n\nNemusíte nic nikomu chystat.\n\n")
			.doesNotContain("domluvte se přímo");
	}

	@Test
	void aMailServerFailureForOnePersonDoesntStopTheNext() throws Exception {
		ask(sam, catan);
		ask(kim, tent);
		doThrow(new MailSendException("connection refused")).doNothing()
			.when(mailSender).send(any(MimeMessage.class));

		leave(sam).andExpect(flash().attributeExists("message"));

		assertThat(sent()).extracting(m -> m.getTo()[0])
			.containsExactlyInAnyOrder("alex@example.com", "kim@example.com");
	}

	@Test
	void aMailServerThatIsDownDoesntUndoTheLeave() throws Exception {
		Loan request = ask(sam, catan);
		doThrow(new MailSendException("connection refused")).when(mailSender).send(any(MimeMessage.class));

		leave(sam).andExpect(flash().attributeExists("message"));

		assertThat(statusOf(request)).isEqualTo(LoanStatus.LAPSED);
		assertThat(groupService.isMember(flat.getId(), sam.getId())).isFalse();
	}
}
