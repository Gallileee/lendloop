package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupNotFoundException;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.group.MemberNotFoundException;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.item.ItemForm;
import io.github.gallileee.lendloop.item.ItemNotFoundException;
import io.github.gallileee.lendloop.item.ItemRepository;
import io.github.gallileee.lendloop.item.ItemService;
import io.github.gallileee.lendloop.loan.LendingModel;
import io.github.gallileee.lendloop.loan.LoanNotFoundException;
import io.github.gallileee.lendloop.loan.LoanRuleException;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.WaitingList;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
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

	@Autowired
	ItemService itemService;

	@Autowired
	PlatformTransactionManager transactions;

	@Autowired
	WaitingList list;

	AppGroup group;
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
		group = groups.create(owner, form);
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

	// It passed the first check before the owner's change was committed.
	@Test
	void noRequestStaysOpenForAThingThatIsTakenOffTheShelfMeanwhile() throws Exception {
		ExecutorService threads = Executors.newSingleThreadExecutor();
		try {
			Future<?> request = new TransactionTemplate(transactions).execute(status -> {
				ItemForm hidden = new ItemForm();
				hidden.setName("Tent");
				hidden.setCategory(Category.OUTDOOR);
				hidden.setAvailable(false);
				itemService.update(tent.getId(), owner, hidden);
				Future<?> waiting = threads.submit(() -> loanService.request(tent.getId(), people.get(0), null));
				assertThatThrownBy(() -> waiting.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
				return waiting;
			});
			assertThatThrownBy(() -> request.get(20, TimeUnit.SECONDS)).hasRootCauseMessage("loan.rule.notLending");
		}
		finally {
			threads.shutdownNow();
		}
		assertThat(jdbc.queryForObject("select count(*) from loan where item_id = ?", Long.class, tent.getId())).isZero();
	}

	private interface Doing {

		void run() throws Exception;
	}

	// Every two of the things people can do, at the same moment: none of them may fail on a lock or leave
	// anything behind that LendingModel.check finds.
	@Test
	void everyTwoActionsAtOnce() throws Exception {
		List<String> names = List.of("approve", "decline", "withdraw", "callOff", "cancelReservation", "handOver", "lendOutside",
				"askNow", "askLater", "join", "stop", "useTurn", "leave", "remove", "leaveOther", "unlist", "deleteItem", "deleteAccount",
				"moveOn", "expire", "deleteGroup");
		ExecutorService threads = Executors.newFixedThreadPool(2);
		String unique = "@pairs.example.com";
		try {
			for (int a = 0; a < names.size(); a++) {
				for (int b = a; b < names.size(); b++) {
					String when = names.get(a) + " and " + names.get(b);
					// Bob has a turn and asked for later days, Cid asked for now, Dan has a reservation, Eve waits.
					String at = "." + a + "." + b + unique;
					AppUser alex = person("Alex", at);
					GroupForm form = new GroupForm();
					form.setName("Pair");
					AppGroup pair = groups.create(alex.getId(), form);
					List<Long> four = new ArrayList<>();
					for (String name : List.of("Bob", "Cid", "Dan", "Eve")) {
						four.add(person(name, at).getId());
						groups.join(pair.getInviteToken(), four.get(four.size() - 1));
					}
					Long bob = four.get(0);
					Long eve = four.get(3);
					Long thing = items.save(new Item(alex, "Thing", null, Category.OUTDOOR, true)).getId();
					Long cids = loanService.request(thing, four.get(1), null).getId();
					Long bobs = loanService.request(thing, bob, null, today.plusDays(20), today.plusDays(25)).getId();
					Long dans = loanService.request(thing, four.get(2), null, today.plusDays(30), today.plusDays(35)).getId();
					loanService.approve(dans, alex.getId(), null);
					jdbc.update("insert into waiting (item_id, user_id, since, turn_until, told_at) values (?, ?, now(), now() + interval '1 day', now())", thing, bob);
					jdbc.update("insert into waiting (item_id, user_id, since, start_date, due_date) values (?, ?, now(), ?, ?)", thing, eve,
							today.plusDays(30), today.plusDays(31));
					Long bobsPlace = jdbc.queryForObject("select id from waiting where user_id = ?", Long.class, bob);
					var actions = Map.<String, Doing>ofEntries(
							Map.entry("approve", () -> loanService.approve(bobs, alex.getId(), null)),
							Map.entry("decline", () -> loanService.decline(bobs, alex.getId())),
							Map.entry("withdraw", () -> loanService.cancel(bobs, bob)),
							Map.entry("callOff", () -> loanService.callOff(dans, alex.getId())),
							Map.entry("cancelReservation", () -> loanService.cancel(dans, four.get(2))),
							Map.entry("handOver", () -> loanService.handOver(dans, alex.getId())),
							Map.entry("lendOutside", () -> loanService.lendToOutsider(thing, alex.getId(), "Grandma", today.plusDays(22))),
							Map.entry("askNow", () -> loanService.request(thing, bob, null)),
							Map.entry("askLater", () -> loanService.request(thing, eve, null, today.plusDays(21), today.plusDays(22))),
							Map.entry("join", () -> list.join(thing, bob, today.plusDays(34), today.plusDays(36))),
							Map.entry("stop", () -> list.leave(bobsPlace, bob)),
							Map.entry("useTurn", () -> loanService.requestInstead(bobsPlace, bob, null, null)),
							Map.entry("leave", () -> groups.leave(pair.getId(), bob)),
							Map.entry("remove", () -> groups.removeMember(pair.getId(), alex.getId(), bob)),
							Map.entry("leaveOther", () -> groups.leave(pair.getId(), four.get(2))),
							Map.entry("unlist", () -> {
								ItemForm hidden = new ItemForm();
								hidden.setName("Thing");
								hidden.setCategory(Category.OUTDOOR);
								hidden.setAvailable(false);
								itemService.update(thing, alex.getId(), hidden);
							}),
							Map.entry("deleteItem", () -> itemService.delete(thing, alex.getId())),
							Map.entry("deleteAccount", () -> accounts.delete(bob, "secret", "127.0.0.1")),
							Map.entry("moveOn", () -> LendingModel.moveOn(app, thing)),
							Map.entry("expire", () -> loanService.expirePast()),
							Map.entry("deleteGroup", () -> groups.delete(pair.getId(), alex.getId(), "Pair")));
					CyclicBarrier start = new CyclicBarrier(2);
					List<Future<?>> running = new ArrayList<>();
					for (String name : List.of(names.get(a), names.get(b))) {
						running.add(threads.submit(() -> {
							start.await(10, TimeUnit.SECONDS);
							actions.get(name).run();
							return null;
						}));
					}
					for (Future<?> one : running) {
						try {
							one.get(30, TimeUnit.SECONDS);
						}
						catch (ExecutionException e) {
							assertThat(e.getCause()).as(when).isInstanceOfAny(LoanRuleException.class, GroupNotFoundException.class,
									MemberNotFoundException.class, ItemNotFoundException.class, LoanNotFoundException.class,
									ItemService.ItemReservedException.class, ItemService.ItemLentOutException.class);
						}
					}
					if (items.existsById(thing)) {
						new LendingModel(app, pair.getId(), thing, alex.getId(), four).check(when);
						items.deleteById(thing);
					}
				}
			}
		}
		finally {
			threads.shutdownNow();
		}
	}

	// It took 11 seconds, growing with the square of the number of requests.
	@Test
	void anApprovalWithHundredsOfOtherRequests() {
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < 300; i++) {
			Long id = person("Q" + i, "@many" + System.nanoTime() + ".example.com").getId();
			groups.join(group.getInviteToken(), id);
			ids.add(loanService.request(tent.getId(), id, null, today.plusDays(3), today.plusDays(4)).getId());
		}
		long start = System.nanoTime();
		loanService.approve(ids.get(0), owner, null);
		long millis = (System.nanoTime() - start) / 1_000_000;
		System.out.println("Approval with 299 others: " + millis + " ms");
		assertThat(millis).isLessThan(4000);
		assertThat(jdbc.queryForObject("select count(*) from waiting where item_id = ?", Long.class, tent.getId())).isEqualTo(299);
	}

	@Test
	void sixPeopleAndTheOwnerDoingRandomThingsAtOnce() throws Exception {
		LendingModel model = new LendingModel(app, group.getId(), tent.getId(), owner, people);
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
