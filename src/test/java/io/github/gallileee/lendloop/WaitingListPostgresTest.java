package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.loan.LendingModel;
import io.github.gallileee.lendloop.loan.LoanRuleException;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

// The waiting list (V28) on real PostgreSQL: the migration of existing entries, and people at the same moment.
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WaitingListPostgresTest {

	private static final int PEOPLE = 6;

	@Autowired
	ApplicationContext app;

	@Autowired
	DataSource dataSource;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	AppUserRepository users;

	@Autowired
	GroupService groups;

	@Autowired
	ItemRepository items;

	@Autowired
	LoanService loanService;

	@Autowired
	AccountDeletionService accounts;

	Long owner;
	Item tent;
	List<Long> people = new ArrayList<>();
	LocalDate today = LocalDate.now();

	@BeforeEach
	void aTentAndPeopleWhoWantIt() {
		String unique = "@" + System.nanoTime() + ".example.com";
		AppUser alex = person("Alex", unique);
		owner = alex.getId();
		GroupForm form = new GroupForm();
		form.setName("Campers");
		AppGroup group = groups.create(owner, form);
		for (int i = 0; i < PEOPLE; i++) {
			Long id = person("P" + i, unique).getId();
			groups.join(group.getInviteToken(), id);
			people.add(id);
		}
		tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
	}

	private AppUser person(String name, String unique) {
		AppUser user = new AppUser(name.toLowerCase() + unique, name, "{noop}secret");
		user.markEmailVerified(Instant.now());
		return users.save(user);
	}

	// The database is shared with the other PostgreSQL tests.
	@AfterEach
	void leaveNoLoansBehind() {
		items.deleteById(tent.getId());
	}

	@Test
	void whoeverWaitedBeforeGoesOnWaiting() {
		String schema = "before_waiting";
		Flyway before = Flyway.configure().dataSource(dataSource).schemas(schema).target("27").load();
		before.migrate();
		String s = schema + ".";
		jdbc.update("insert into " + s + "app_user (id, email, display_name, password_hash, created_at) values (1, 'a@example.com', 'A', 'x', now()), (2, 'b@example.com', 'B', 'x', now())");
		jdbc.update("insert into " + s + "item (id, owner_id, name, category, available, created_at, search_text, search_stems) values (1, 1, 'Tent', 'OUTDOOR', true, now(), 'tent', 'tent')");
		jdbc.update("insert into " + s + "loan (item_id, borrower_name, status, due_date, requested_at, active_item_id) values (1, 'Grandma', 'ACTIVE', current_date, now(), 1)");
		jdbc.update("insert into " + s + "return_watch (item_id, user_id, created_at) values (1, 2, '2026-12-01T10:00:00Z')");
		Flyway.configure().dataSource(dataSource).schemas(schema).load().migrate();
		assertThat(jdbc.queryForObject("select count(*) from " + s + "waiting where user_id = 2 and since = '2026-12-01T10:00:00Z' "
				+ "and start_date is null and turn_until is null and not from_request", Long.class)).isOne();
		jdbc.execute("drop schema " + schema + " cascade");
	}

	// A request locks the item, so it either sees the approval or is closed by it.
	@RepeatedTest(10)
	void noRequestStaysOpenBehindAnApproval() throws Exception {
		Long first = loanService.request(tent.getId(), people.get(0), null, today.plusDays(3), today.plusDays(9)).getId();
		CyclicBarrier start = new CyclicBarrier(PEOPLE);
		ExecutorService threads = Executors.newFixedThreadPool(PEOPLE);
		try {
			List<Future<?>> running = new ArrayList<>();
			running.add(threads.submit(() -> {
				start.await(10, TimeUnit.SECONDS);
				return loanService.approve(first, owner, null);
			}));
			for (Long person : people.subList(1, PEOPLE)) {
				running.add(threads.submit(() -> {
					start.await(10, TimeUnit.SECONDS);
					try {
						loanService.request(tent.getId(), person, null, today.plusDays(5), today.plusDays(6));
					}
					catch (LoanRuleException e) {
						assertThat(e).hasMessage("loan.rule.daysTaken");
					}
					return null;
				}));
			}
			for (Future<?> one : running) {
				one.get(20, TimeUnit.SECONDS);
			}
		}
		finally {
			threads.shutdownNow();
		}
		assertThat(jdbc.queryForObject("select count(*) from loan where item_id = ? and status = 'REQUESTED'", Long.class, tent.getId())).isZero();
		assertThat(jdbc.queryForObject("select count(*) from waiting where item_id = ?", Long.class, tent.getId()))
			.isEqualTo(jdbc.queryForObject("select count(*) from loan where item_id = ? and status = 'TAKEN'", Long.class, tent.getId()));
	}

	// The approval puts the request of someone else in the line, while that person's account and with it their
	// request and place are deleted.
	@RepeatedTest(10)
	void someoneInLineDeletesTheirAccountDuringAnApproval() throws Exception {
		Long first = loanService.request(tent.getId(), people.get(0), null, today.plusDays(3), today.plusDays(9)).getId();
		loanService.request(tent.getId(), people.get(1), null, today.plusDays(5), today.plusDays(6));
		CyclicBarrier start = new CyclicBarrier(2);
		ExecutorService threads = Executors.newFixedThreadPool(2);
		try {
			var approval = threads.submit(() -> {
				start.await(10, TimeUnit.SECONDS);
				return loanService.approve(first, owner, null);
			});
			var deletion = threads.submit(() -> {
				start.await(10, TimeUnit.SECONDS);
				return accounts.delete(people.get(1), "secret", "127.0.0.1");
			});
			approval.get(20, TimeUnit.SECONDS);
			assertThat(deletion.get(20, TimeUnit.SECONDS)).isEqualTo(AccountDeletionService.Result.DELETED);
		}
		finally {
			threads.shutdownNow();
		}
		assertThat(users.existsById(people.get(1))).isFalse();
	}

	@Test
	void sixPeopleAndTheOwnerDoingRandomThingsAtOnce() throws Exception {
		LendingModel model = new LendingModel(app, tent.getId(), owner, people);
		AtomicInteger done = new AtomicInteger();
		AtomicInteger tryAgain = new AtomicInteger();
		ExecutorService threads = Executors.newFixedThreadPool(6);
		try {
			for (int round = 0; round < 30; round++) {
				List<Future<?>> running = new ArrayList<>();
				for (int t = 0; t < 6; t++) {
					Random random = new Random(round * 100L + t);
					running.add(threads.submit(() -> {
						for (int i = 0; i < 25; i++) {
							try {
								done.addAndGet(model.step(random) ? 1 : 0);
							}
							// Two changes waited for each other; the page says to try again.
							catch (PessimisticLockingFailureException e) {
								tryAgain.incrementAndGet();
							}
						}
					}));
				}
				for (Future<?> one : running) {
					one.get(60, TimeUnit.SECONDS);
				}
				if (round % 2 == 1) {
					model.aDayPasses();
				}
				model.check("round " + round);
			}
		}
		finally {
			threads.shutdownNow();
		}
		assertThat(done.get()).isGreaterThan(300);
		assertThat(tryAgain.get()).as("changes that waited for each other, of " + done).isZero();
	}
}
