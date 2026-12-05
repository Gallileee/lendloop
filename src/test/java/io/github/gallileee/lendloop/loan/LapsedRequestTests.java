package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

import io.github.gallileee.lendloop.WebTest;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.security.AppUserDetails;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.net.URI;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

// Open requests close (LAPSED) when the borrower and the owner stop sharing a group.
// Alex owns "Flat 4B" with Sam and Kim in it; Alex owns a drill, Sam owns a tent.
class LapsedRequestTests extends WebTest {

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

	AppUser alex;
	AppUser sam;
	AppUser kim;
	AppGroup flat;
	Item drill;
	Item tent;

	@BeforeEach
	void setUp() {
		alex = users.save(new AppUser("alex@example.com", "Alex", "{noop}x"));
		sam = users.save(new AppUser("sam@example.com", "Sam", "{noop}x"));
		kim = users.save(new AppUser("kim@example.com", "Kim", "{noop}x"));
		flat = group(alex, "Flat 4B");
		groupService.join(flat.getInviteToken(), sam.getId());
		groupService.join(flat.getInviteToken(), kim.getId());
		drill = items.save(new Item(alex, "Cordless drill", null, Category.TOOL, true));
		tent = items.save(new Item(sam, "Two-person tent", null, Category.OUTDOOR, true));
	}

	private AppGroup group(AppUser owner, String name) {
		GroupForm form = new GroupForm();
		form.setName(name);
		return groupService.create(owner.getId(), form);
	}

	private static RequestPostProcessor as(AppUser user) {
		return user(AppUserDetails.from(user));
	}

	private LoanStatus statusOf(Loan loan) {
		return loans.findById(loan.getId()).orElseThrow().getStatus();
	}

	@Test
	void leavingClosesTheLeaversRequestsAndThoseForTheirThings() throws Exception {
		Loan samAsksForDrill = loanService.request(drill.getId(), sam.getId(), null);
		Loan kimAsksForTent = loanService.request(tent.getId(), kim.getId(), null);
		Loan kimAsksForDrill = loanService.request(drill.getId(), kim.getId(), null);

		mvc.perform(post("/groups/{id}/leave", flat.getId()).with(as(sam)).with(csrf()))
			.andExpect(redirectedUrl("/groups"))
			.andExpect(flash().attribute("message", "You left the group. 2 open borrow requests were closed, "
					+ "because the people in them no longer share a group."));

		assertThat(statusOf(samAsksForDrill)).isEqualTo(LoanStatus.LAPSED);
		assertThat(statusOf(kimAsksForTent)).isEqualTo(LoanStatus.LAPSED);
		assertThat(statusOf(kimAsksForDrill)).as("Kim and Alex are still together").isEqualTo(LoanStatus.REQUESTED);
		assertThat(loans.findById(samAsksForDrill.getId()).orElseThrow().getDecidedAt()).isNotNull();

		// Alex can't lend the drill to Sam any more through the old request, and sees it in history.
		mvc.perform(post("/loans/{id}/approve", samAsksForDrill.getId()).with(as(alex)).with(csrf())
				.param("dueDate", LocalDate.now().plusDays(7).toString()));
		assertThat(statusOf(samAsksForDrill)).isEqualTo(LoanStatus.LAPSED);
		mvc.perform(get("/loans").with(as(alex)))
			.andExpect(content().string(containsString("Closed: no shared group")));
		assertThat(loanService.openRequestsFor(alex.getId())).isEqualTo(1);
	}

	@Test
	void requestsBetweenPeopleWhoShareAnotherGroupStayOpen() throws Exception {
		AppGroup climbing = group(alex, "Climbing");
		groupService.join(climbing.getInviteToken(), sam.getId());
		Loan samAsksForDrill = loanService.request(drill.getId(), sam.getId(), null);

		mvc.perform(post("/groups/{id}/leave", flat.getId()).with(as(sam)).with(csrf()))
			.andExpect(flash().attribute("message", "You left the group."));

		assertThat(statusOf(samAsksForDrill)).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void agreedLoansAndFinishedRequestsAreLeftAlone() throws Exception {
		Loan lent = loanService.request(drill.getId(), sam.getId(), null);
		loanService.approve(lent.getId(), alex.getId(), LocalDate.now().plusDays(7));
		Loan withdrawn = loanService.request(tent.getId(), kim.getId(), null);
		loanService.cancel(withdrawn.getId(), kim.getId());

		groupService.leave(flat.getId(), sam.getId());

		assertThat(statusOf(lent)).isEqualTo(LoanStatus.ACTIVE);
		assertThat(statusOf(withdrawn)).isEqualTo(LoanStatus.CANCELLED);
	}

	@Test
	void removingAMemberClosesTheirRequestsAndSaysSo() throws Exception {
		Loan samAsksForDrill = loanService.request(drill.getId(), sam.getId(), null);

		mvc.perform(post("/groups/{id}/members/{u}/remove", flat.getId(), sam.getId()).with(as(alex)).with(csrf()))
			.andExpect(flash().attribute("message", "Sam is no longer in the group. The invite link was replaced, "
					+ "so they can't rejoin with it. 1 open borrow request was closed, because the people in it "
					+ "no longer share a group."));

		assertThat(statusOf(samAsksForDrill)).isEqualTo(LoanStatus.LAPSED);
		mvc.perform(get("/loans").with(as(sam)))
			.andExpect(content().string(not(containsString("Your requests"))))
			.andExpect(content().string(containsString("Closed: no shared group")));
	}

	@Test
	void deletingAGroupClosesRequestsBetweenEveryoneWhoNowShareNoGroup() throws Exception {
		AppGroup climbing = group(kim, "Climbing");
		groupService.join(climbing.getInviteToken(), sam.getId());
		Loan samAsksForDrill = loanService.request(drill.getId(), sam.getId(), null);
		Loan kimAsksForTent = loanService.request(tent.getId(), kim.getId(), null);
		Loan kimAsksForDrill = loanService.request(drill.getId(), kim.getId(), null);

		mvc.perform(post("/groups/{id}/delete", flat.getId()).with(as(alex)).with(csrf())
				.param("confirmName", "Flat 4B"))
			.andExpect(flash().attribute("message", "Flat 4B was deleted. Everyone's things and loans are kept. "
					+ "2 open borrow requests were closed, because the people in them no longer share a group."));

		assertThat(statusOf(samAsksForDrill)).isEqualTo(LoanStatus.LAPSED);
		assertThat(statusOf(kimAsksForDrill)).isEqualTo(LoanStatus.LAPSED);
		assertThat(statusOf(kimAsksForTent)).as("Kim and Sam still climb together").isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void afterRejoiningTheSameThingCanBeAskedForAgain() throws Exception {
		Loan first = loanService.request(drill.getId(), sam.getId(), null);
		groupService.leave(flat.getId(), sam.getId());

		groupService.join(flat.getInviteToken(), sam.getId());
		Loan second = loanService.request(drill.getId(), sam.getId(), null);

		assertThat(statusOf(first)).isEqualTo(LoanStatus.LAPSED);
		assertThat(statusOf(second)).isEqualTo(LoanStatus.REQUESTED);
	}

	@Test
	void theMessageAndTheStatusAreCzechToo() throws Exception {
		loanService.request(drill.getId(), sam.getId(), null);
		loanService.request(tent.getId(), kim.getId(), null);

		mvc.perform(post(URI.create("/groups/" + flat.getId() + "/leave?lang=cs")).with(as(sam)).with(csrf()))
			.andExpect(flash().attribute("message", "Opustili jste skupinu. 2 otevřené žádosti o půjčení se "
					+ "uzavřely, protože lidé v nich už nemají společnou skupinu."));
		mvc.perform(get(URI.create("/loans?lang=cs")).with(as(sam)))
			.andExpect(content().string(containsString("Uzavřeno: žádná společná skupina")));
	}
}
