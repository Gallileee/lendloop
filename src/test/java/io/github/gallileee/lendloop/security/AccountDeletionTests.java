package io.github.gallileee.lendloop.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.authenticated;
import static org.springframework.security.test.web.servlet.response.SecurityMockMvcResultMatchers.unauthenticated;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.AppGroupRepository;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanRepository;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.time.Instant;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.ResultActions;

// Deleting your own account from Settings: the password, the rules that block it, what goes with
// the account and what stays. Each device is a real session from logging in.
class AccountDeletionTests extends WebTest {

	private static final String PASSWORD = "kims password 12345";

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
	GroupService groupService;

	@Autowired
	AppGroupRepository groups;

	AppUser kim;
	AppUser alex;

	@BeforeEach
	void createUsers() {
		kim = users.save(new AppUser("kim@example.com", "Kim", passwordEncoder.encode(PASSWORD)));
		alex = users.save(new AppUser("alex@example.com", "Alex", passwordEncoder.encode("alexs password 123")));
	}

	private MockHttpSession logIn() throws Exception {
		return (MockHttpSession) mvc.perform(post("/login").with(csrf())
			.param("email", "kim@example.com")
			.param("password", PASSWORD))
			.andExpect(authenticated())
			.andReturn()
			.getRequest()
			.getSession(false);
	}

	private ResultActions delete(MockHttpSession session, String password) throws Exception {
		return mvc.perform(post("/settings/delete").session(session).with(csrf()).param("currentPassword", password));
	}

	private AppGroup group(AppUser owner, String name) {
		GroupForm form = new GroupForm();
		form.setName(name);
		return groupService.create(owner.getId(), form);
	}

	@Test
	void deletingTheAccountRemovesItsDataAndLogsOut() throws Exception {
		AppGroup alone = group(kim, "Kim's shelf");
		AppGroup flat = group(alex, "Flat 4B");
		groupService.join(flat.getInviteToken(), kim.getId());
		Item kimsTent = items.save(new Item(kim, "Two-person tent", null, Category.OUTDOOR, true));
		Item alexsDrill = items.save(new Item(alex, "Cordless drill", null, Category.TOOL, true));
		// Alex asked for Kim's tent; Kim borrowed Alex's drill and gave it back.
		Loan alexsRequest = loanService.request(kimsTent.getId(), alex.getId(), "for the weekend");
		Loan kimsLoan = loanService.request(alexsDrill.getId(), kim.getId(), null);
		loanService.approve(kimsLoan.getId(), alex.getId(), LocalDate.now().plusDays(7));
		loanService.markReturned(kimsLoan.getId(), alex.getId());
		MockHttpSession laptop = logIn();
		MockHttpSession phone = logIn();

		delete(laptop, PASSWORD).andExpect(redirectedUrl("/login?deleted"));

		assertThat(users.findById(kim.getId())).isEmpty();
		assertThat(items.findById(kimsTent.getId())).isEmpty();
		assertThat(loans.findById(alexsRequest.getId())).isEmpty();
		assertThat(groups.findById(alone.getId())).as("a group Kim was alone in").isEmpty();
		// Alex's things and group stay, without Kim.
		assertThat(items.findById(alexsDrill.getId())).isPresent();
		assertThat(loans.findById(kimsLoan.getId())).hasValueSatisfying(loan -> assertThat(loan.getBorrower()).isNull());
		assertThat(groups.findById(flat.getId())).isPresent();
		assertThat(groupService.isMember(flat.getId(), kim.getId())).isFalse();
		assertThat(users.findById(alex.getId())).isPresent();

		mvc.perform(get("/items").session(laptop)).andExpect(redirectedUrl("/login"));
		mvc.perform(get("/items").session(phone)).andExpect(redirectedUrl("/login?ended"));
		mvc.perform(post("/login").with(csrf()).param("email", "kim@example.com").param("password", PASSWORD))
			.andExpect(unauthenticated());
	}

	@Test
	void theLoginPageSaysTheAccountWasDeleted() throws Exception {
		mvc.perform(get("/login").param("deleted", ""))
			.andExpect(content().string(containsString("Your account was deleted.")));
		mvc.perform(get("/login").param("deleted", "").header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("Váš účet byl smazán.")));
	}

	@Test
	void aWrongPasswordDeletesNothing() throws Exception {
		MockHttpSession laptop = logIn();

		delete(laptop, "not my password")
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("deleteForm", "currentPassword", "settings.password.wrong"))
			.andExpect(content().string(not(containsString("not my password"))));

		assertThat(users.findById(kim.getId())).isPresent();
		mvc.perform(get("/items").session(laptop)).andExpect(status().isOk());
	}

	@Test
	void wrongPasswordsCountLikeFailedLogins() throws Exception {
		MockHttpSession laptop = logIn();
		for (int i = 0; i < 5; i++) {
			delete(laptop, "guess " + i);
		}

		delete(laptop, PASSWORD)
			.andExpect(status().isOk())
			.andExpect(model().attributeHasFieldErrorCode("deleteForm", "currentPassword", "settings.password.blocked"));
		assertThat(users.findById(kim.getId())).isPresent();
	}

	@Test
	void owningAGroupWithOtherMembersBlocksIt() throws Exception {
		AppGroup flat = group(kim, "Flat 4B");
		groupService.join(flat.getInviteToken(), alex.getId());
		MockHttpSession laptop = logIn();

		mvc.perform(get("/settings").session(laptop))
			.andExpect(content().string(containsString("Before you can delete your account:")))
			.andExpect(content().string(containsString("hand over or delete the group “Flat 4B”")))
			.andExpect(content().string(not(containsString("id=\"delete-current-password\""))));

		delete(laptop, PASSWORD).andExpect(status().isOk());
		assertThat(users.findById(kim.getId())).isPresent();
		assertThat(groupService.isMember(flat.getId(), alex.getId())).isTrue();
	}

	@Test
	void aLoanStillOutWithAnotherAccountBlocksIt() throws Exception {
		AppGroup flat = group(alex, "Flat 4B");
		groupService.join(flat.getInviteToken(), kim.getId());
		Item drill = items.save(new Item(alex, "Cordless drill", null, Category.TOOL, true));
		Loan borrowed = loanService.request(drill.getId(), kim.getId(), null);
		loanService.approve(borrowed.getId(), alex.getId(), LocalDate.now().plusDays(7));
		MockHttpSession laptop = logIn();

		mvc.perform(get("/settings").session(laptop))
			.andExpect(content().string(containsString("1 loan isn&#39;t returned yet")));
		delete(laptop, PASSWORD).andExpect(status().isOk());
		assertThat(users.findById(kim.getId())).isPresent();

		// Lent by Kim to Alex counts the same way.
		loanService.markReturned(borrowed.getId(), alex.getId());
		Item tent = items.save(new Item(kim, "Two-person tent", null, Category.OUTDOOR, true));
		Loan lent = loanService.request(tent.getId(), alex.getId(), null);
		loanService.approve(lent.getId(), kim.getId(), LocalDate.now().plusDays(7));
		mvc.perform(get("/settings").session(laptop))
			.andExpect(content().string(containsString("1 loan isn&#39;t returned yet")));

		loanService.markReturned(lent.getId(), kim.getId());
		mvc.perform(get("/settings").session(laptop))
			.andExpect(content().string(not(containsString("Before you can delete your account:"))))
			.andExpect(content().string(containsString("id=\"delete-current-password\"")));
	}

	@Test
	void aLoanToSomeoneOutsideTheAppDoesNotBlockIt() throws Exception {
		Item tent = items.save(new Item(kim, "Two-person tent", null, Category.OUTDOOR, true));
		Loan outside = loans.save(Loan.toOutsider(tent, "Granny", LocalDate.now().plusDays(7), Instant.now()));
		MockHttpSession laptop = logIn();

		delete(laptop, PASSWORD).andExpect(redirectedUrl("/login?deleted"));

		assertThat(users.findById(kim.getId())).isEmpty();
		assertThat(loans.findById(outside.getId())).isEmpty();
	}

	@Test
	void theBlockersAreInCzechToo() throws Exception {
		AppGroup flat = group(kim, "Byt 4B");
		groupService.join(flat.getInviteToken(), alex.getId());
		Item drill = items.save(new Item(alex, "Vrtačka", null, Category.TOOL, true));
		Item saw = items.save(new Item(alex, "Pila", null, Category.TOOL, true));
		for (Item item : new Item[] { drill, saw }) {
			Loan loan = loanService.request(item.getId(), kim.getId(), null);
			loanService.approve(loan.getId(), alex.getId(), LocalDate.now().plusDays(7));
		}
		MockHttpSession laptop = logIn();

		mvc.perform(get("/settings").session(laptop).header("Accept-Language", "cs"))
			.andExpect(content().string(containsString("Smazat účet")))
			.andExpect(content().string(containsString("Než budete moct účet smazat:")))
			.andExpect(content().string(containsString("předejte nebo smažte skupinu „Byt 4B“")))
			.andExpect(content().string(containsString("2 půjčené věci ještě nejsou vrácené")));
	}

	@Test
	void settingsOffersItWithAPasswordField() throws Exception {
		MockHttpSession laptop = logIn();

		mvc.perform(get("/settings").session(laptop))
			.andExpect(content().string(containsString("Delete account")))
			.andExpect(content().string(containsString("id=\"delete-current-password\"")))
			.andExpect(content().string(containsString("This can&#39;t be undone.")))
			.andExpect(content().string(containsString("the other person may get an email that you&#39;re no longer on Lendloop.")));
	}
}
