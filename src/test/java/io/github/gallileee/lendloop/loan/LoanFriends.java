package io.github.gallileee.lendloop.loan;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import io.github.gallileee.lendloop.web.Dates;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.ResultActions;

// What ExtensionTests and ReturnWatchTests start from: Alex owns Catan and has lent it to Sam until
// `due`; Kim is in the same group. Everyone can be emailed, by a mock mail server.
abstract class LoanFriends extends WebTest {

	@MockitoBean
	JavaMailSender mailSender;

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
	Dates dates;

	AppUser alex;
	AppUser sam;
	AppUser kim;
	AppGroup flat;
	Item catan;
	Long loanId;
	LocalDate due;

	@BeforeEach
	void lendCatanToSam() {
		when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
		alex = person("Alex");
		sam = person("Sam");
		kim = person("Kim");
		flat = group("Flat 4B", alex, sam, kim);
		catan = items.save(new Item(alex, "Catan", null, Category.GAME, true));
		due = dates.today().plusDays(5);
		loanId = loanService.request(catan.getId(), sam.getId(), null).getId();
		loanService.approve(loanId, alex.getId(), due);
		clearInvocations(mailSender);
	}

	AppUser person(String name) {
		AppUser user = new AppUser(name.toLowerCase() + "@example.com", name, "{noop}secret");
		user.markEmailVerified(Instant.parse("2026-11-01T12:00:00Z"));
		return users.save(user);
	}

	AppGroup group(String name, AppUser owner, AppUser... others) {
		GroupForm form = new GroupForm();
		form.setName(name);
		AppGroup group = groupService.create(owner.getId(), form);
		for (AppUser other : others) {
			groupService.join(group.getInviteToken(), other.getId());
		}
		return group;
	}

	void change(AppUser user, Consumer<AppUser> change) {
		AppUser saved = users.findById(user.getId()).orElseThrow();
		change.accept(saved);
		users.save(saved);
	}

	Loan loan() {
		return loans.findWithParties(loanId).orElseThrow();
	}

	// Name-value pairs as form fields.
	ResultActions send(AppUser who, String path, Object... fields) throws Exception {
		var request = post(path).with(user(AppUserDetails.from(who))).with(csrf());
		for (int i = 0; i < fields.length; i += 2) {
			request.param((String) fields[i], fields[i + 1].toString());
		}
		return mvc.perform(request);
	}

	String page(AppUser who, String path) throws Exception {
		return mvc.perform(get(path).with(user(AppUserDetails.from(who)))).andReturn().getResponse().getContentAsString();
	}

	// The emails sent since the last look, in order; some are sent in the background.
	List<Sent> mails(int count) {
		ArgumentCaptor<MimeMessage> mail = ArgumentCaptor.forClass(MimeMessage.class);
		verify(mailSender, timeout(5000).times(count)).send(mail.capture());
		clearInvocations(mailSender);
		return mail.getAllValues().stream().map(Sent::new).toList();
	}

	void noMail() {
		verify(mailSender, after(300).never()).send(any(MimeMessage.class));
	}
}
