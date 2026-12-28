package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.item.ItemService;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanRepository;
import io.github.gallileee.lendloop.loan.LoanRuleException;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.LoanStatus;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.junit.jupiter.Testcontainers;

// Reservations (V27) on real PostgreSQL: the queries, and several people at once.
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class ReservationPostgresTest {

	private static final int PEOPLE = 6;

	@Autowired
	AppUserRepository users;

	@Autowired
	GroupService groups;

	@Autowired
	ItemRepository items;

	@Autowired
	ItemService itemService;

	@Autowired
	LoanService loanService;

	@Autowired
	LoanRepository loans;

	Long owner;
	Item tent;
	List<Long> people = new ArrayList<>();
	LocalDate today = LocalDate.now();

	@BeforeEach
	void aTentAndPeopleWhoWantIt() {
		String unique = "@" + System.nanoTime() + ".example.com";
		AppUser alex = users.save(new AppUser("alex" + unique, "Alex", "{noop}secret"));
		owner = alex.getId();
		GroupForm form = new GroupForm();
		form.setName("Campers");
		AppGroup group = groups.create(owner, form);
		for (int i = 0; i < PEOPLE; i++) {
			Long id = users.save(new AppUser("p" + i + unique, "P" + i, "{noop}secret")).getId();
			groups.join(group.getInviteToken(), id);
			people.add(id);
		}
		tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
	}

	// The database is shared with the other PostgreSQL tests. The loans go with the tent.
	@AfterEach
	void leaveNoLoansBehind() {
		if (items.existsById(tent.getId())) {
			items.deleteById(tent.getId());
		}
	}

	// Another reservation's loan ends when its borrower keeps the thing, so three rows are locked here.
	@RepeatedTest(5)
	void handingOverToWhoHasItWhileItIsReturnedOrDeletedDoesNotDeadlock() throws Exception {
		Loan next = loanService.request(tent.getId(), people.get(0), null, today.plusDays(3), today.plusDays(6));
		loanService.approve(next.getId(), owner, null);
		Loan now = loanService.request(tent.getId(), people.get(0), null);
		loanService.approve(now.getId(), owner, today.plusDays(2));
		atOnce(List.of(() -> loanService.handOver(next.getId(), owner), () -> loanService.markReturned(now.getId(), owner),
				() -> loanService.cancel(next.getId(), people.get(0))));
		assertThat(loans.findById(now.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.RETURNED);
		assertThat(loans.findById(next.getId()).orElseThrow().getStatus()).isIn(LoanStatus.ACTIVE, LoanStatus.CANCELLED);
	}

	// Runs them all at the same moment and gives how many went through; the others must be told why.
	private int atOnce(List<Runnable> actions) throws Exception {
		CyclicBarrier start = new CyclicBarrier(actions.size());
		ExecutorService threads = Executors.newFixedThreadPool(actions.size());
		try {
			List<Future<Boolean>> running = new ArrayList<>();
			for (Runnable action : actions) {
				running.add(threads.submit(() -> {
					start.await(10, TimeUnit.SECONDS);
					try {
						action.run();
						return true;
					}
					catch (LoanRuleException e) {
						return false;
					}
				}));
			}
			int done = 0;
			for (Future<Boolean> one : running) {
				done += one.get(20, TimeUnit.SECONDS) ? 1 : 0;
			}
			return done;
		}
		finally {
			threads.shutdownNow();
		}
	}

	@RepeatedTest(5)
	void sixApprovalsForOverlappingDaysAndOnePasses() throws Exception {
		List<Runnable> approvals = new ArrayList<>();
		for (int i = 0; i < PEOPLE; i++) {
			Long id = loanService.request(tent.getId(), people.get(i), null, today.plusDays(10 + i), today.plusDays(20 + i)).getId();
			approvals.add(() -> loanService.approve(id, owner, null));
		}
		assertThat(atOnce(approvals)).isOne();
		assertThat(loans.findTaking(List.of(tent.getId()))).hasSize(1);
	}

	@RepeatedTest(5)
	void handingOverAndCallingOffAtOnceIsOneOfThem() throws Exception {
		Loan loan = loanService.request(tent.getId(), people.get(0), null, today.plusDays(1), today.plusDays(2));
		loanService.approve(loan.getId(), owner, null);
		assertThat(atOnce(List.of(() -> loanService.handOver(loan.getId(), owner),
				() -> loanService.cancel(loan.getId(), people.get(0))))).isOne();
		assertThat(loans.findById(loan.getId()).orElseThrow().getStatus()).isIn(LoanStatus.ACTIVE, LoanStatus.CANCELLED);
	}

	@RepeatedTest(5)
	void lendingNowAndReservingTheSameDaysAtOnceIsOneOfThem() throws Exception {
		Loan loan = loanService.request(tent.getId(), people.get(0), null, today.plusDays(3), today.plusDays(6));
		assertThat(atOnce(List.of(() -> loanService.approve(loan.getId(), owner, null),
				() -> loanService.lendToOutsider(tent.getId(), owner, "Grandma", today.plusDays(5))))).isOne();
	}

	// Deleting takes the item's loans along, which the approval has locked before it asks for the item.
	@RepeatedTest(10)
	void approvingWhileTheThingIsBeingDeletedDoesNotDeadlock() throws Exception {
		Loan loan = loanService.request(tent.getId(), people.get(0), null, today.plusDays(3), today.plusDays(6));
		atOnce(List.of(() -> loanService.approve(loan.getId(), owner, null), () -> {
			try {
				itemService.delete(tent.getId(), owner);
			}
			catch (ItemService.ItemReservedException e) {
				throw new LoanRuleException("the approval was first");
			}
		}));
		assertThat(loans.findById(loan.getId()).isPresent()).isEqualTo(items.findById(tent.getId()).isPresent());
	}

	@Test
	void theQueriesWorkOnPostgres() {
		Loan first = loanService.request(tent.getId(), people.get(0), null, today.plusDays(1), today.plusDays(2));
		loanService.request(tent.getId(), people.get(1), null, today.plusDays(2), today.plusDays(4));
		loanService.approve(first.getId(), owner, null);
		assertThat(loanService.overview(owner).promised()).hasSize(1);
		assertThat(loanService.clashes(loanService.overview(owner).incomingRequests())).hasSize(1);
		assertThat(loanService.dueDateRanges(List.of(tent.getId())).get(tent.getId()).max()).isEqualTo(today);
		assertThat(loanService.stateFor(List.of(tent), people.get(1)).reservations(tent.getId())).hasSize(1);
		assertThat(loans.findPast(today.plusDays(3))).contains(first.getId());
		assertThat(loans.findReservedFrom(today.plusDays(1))).extracting(Loan::getId).contains(first.getId());
		loanService.expirePast();
		assertThat(loans.findById(first.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.RESERVED);
	}
}
