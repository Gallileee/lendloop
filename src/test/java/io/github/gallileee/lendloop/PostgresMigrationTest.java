package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.github.gallileee.lendloop.calendar.CalendarService;
import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.group.ItemFilter;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.loan.DeletedBorrowerMigrationTest;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanRepository;
import io.github.gallileee.lendloop.loan.LoanRuleException;
import io.github.gallileee.lendloop.loan.LoanService;
import io.github.gallileee.lendloop.loan.LoanStatus;
import io.github.gallileee.lendloop.loan.WaitingList;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataIntegrityViolationException;
import io.github.gallileee.lendloop.item.ItemForm;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.security.EmailChangeService;
import io.github.gallileee.lendloop.security.EmailVerificationService;
import io.github.gallileee.lendloop.security.PasswordResetService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import io.github.gallileee.lendloop.item.ItemService;
import io.github.gallileee.lendloop.item.MyThingsFilter;
import io.github.gallileee.lendloop.item.PhotoConverter;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.testcontainers.junit.jupiter.Testcontainers;

// The other tests run on H2. This one runs the Flyway migrations and a round trip on real
// PostgreSQL, so SQL that only H2 accepts is caught. Skipped where Docker isn't available;
// CI (GitHub Actions) has Docker, so it always runs there.
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PostgresMigrationTest {

	@Autowired
	AppUserRepository users;

	@Autowired
	ItemService itemService;

	@Autowired
	PhotoConverter photoConverter;

	@Autowired
	GroupService groupService;

	@Autowired
	LoanService loanService;

	@Autowired
	LoanRepository loans;

	@Autowired
	WaitingList waitingList;

	@Autowired
	PasswordResetService passwordResets;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	EmailVerificationService emailVerifications;

	@Autowired
	EmailChangeService emailChanges;

	@Autowired
	AccountDeletionService accountDeletion;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	JdbcConnectionDetails postgres;

	// Password reset tokens: the delete queries and the insert, on PostgreSQL. (Without a mail
	// server the email only goes to the log.)
	@Autowired
	CalendarService calendars;

	@Test
	void aCalendarLinkCanBeMadeReplacedAndTurnedOff() {
		AppUser user = users.save(new AppUser("calendar@example.com", "Cal", "{noop}x"));
		assertThat(calendars.linkOf(user.getId())).isEmpty();
		calendars.makeLink(user.getId());
		String token = calendars.linkOf(user.getId()).orElseThrow().replaceAll(".*/|\\.ics$", "");
		assertThat(calendars.calendarFor(token)).hasValueSatisfying(c -> assertThat(c).startsWith("BEGIN:VCALENDAR"));
		calendars.turnOff(user.getId());
		assertThat(calendars.calendarFor(token)).isEmpty();
	}

	@Test
	void passwordResetTokensWorkOnPostgres() {
		users.save(new AppUser("pg-reset@example.com", "Reset", "{noop}irrelevant"));

		passwordResets.requestReset("pg-reset@example.com", "192.0.2.1");
		passwordResets.requestReset("PG-Reset@example.com", "192.0.2.1");

		assertThat(jdbc.queryForObject("""
				select count(*) from password_reset_token t join app_user u on u.id = t.user_id
				where u.email = 'pg-reset@example.com'""", Integer.class)).as("only the newest link").isOne();
		assertThat(passwordResets.isUsable("x".repeat(43))).isFalse();
	}

	// Email confirmation tokens (V10) and the banner's query, on PostgreSQL.
	@Test
	void emailVerificationTokensWorkOnPostgres() {
		AppUser user = users.save(new AppUser("pg-verify@example.com", "Verify", "{noop}irrelevant"));

		emailVerifications.sendLink(user.getId());
		emailVerifications.resend(user.getId(), "192.0.2.1");

		assertThat(jdbc.queryForObject("select count(*) from email_verification_token where user_id = ?",
				Integer.class, user.getId())).as("only the newest link").isOne();
		assertThat(users.existsByIdAndEmailVerifiedAtIsNull(user.getId())).isTrue();
		assertThat(emailVerifications.verify("x".repeat(43))).isEmpty();
	}

	// Unconfirmed account cleanup (V15): the "not exists" conditions in a select, an update and a
	// delete, on PostgreSQL. Uses the repository directly, since other tests' users share this
	// database and UnconfirmedAccountCleanup.run would warn or delete them too.
	@Test
	void unconfirmedAccountQueriesWorkOnPostgres() {
		AppUser unused = users.save(new AppUser("pg-unused@example.com", "Unused", "{noop}irrelevant"));
		AppUser withItem = users.save(new AppUser("pg-item@example.com", "Item", "{noop}irrelevant"));
		ItemForm form = new ItemForm();
		form.setName("Ladder");
		form.setCategory(Category.TOOL);
		itemService.create(withItem.getId(), form);
		Instant later = Instant.now().plusSeconds(60);

		assertThat(users.findUnusedToWarn(later)).contains(unused.getId()).doesNotContain(withItem.getId());
		jdbc.update("update app_user set deletion_warned_at = ? where id in (?, ?)", java.sql.Timestamp.from(Instant.now()),
				unused.getId(), withItem.getId());

		Integer forgotten = transactions.execute(status -> users.forgetWarningsOfUsedAccounts());
		assertThat(forgotten).isGreaterThanOrEqualTo(1);
		assertThat(users.findById(withItem.getId()).orElseThrow().getDeletionWarnedAt()).isNull();
		assertThat(users.findUnusedToDelete(later, later)).contains(unused.getId()).doesNotContain(withItem.getId());
		Integer keptCount = transactions.execute(status -> users.deleteIfUnused(withItem.getId()));
		assertThat(keptCount).isZero();
		Integer deletedCount = transactions.execute(status -> users.deleteIfUnused(unused.getId()));
		assertThat(deletedCount).isOne();
		assertThat(users.existsById(unused.getId())).isFalse();
	}

	// Pending email changes (V14): the insert, the "pending" query and the delete queries.
	@Test
	void emailChangeTokensWorkOnPostgres() {
		AppUser user = users.save(new AppUser("pg-change@example.com", "Change", "{noop}pg password"));

		assertThat(emailChanges.request(user.getId(), "pg-first@example.com", "pg password", "192.0.2.2"))
			.isEqualTo(EmailChangeService.RequestResult.SENT);
		assertThat(emailChanges.request(user.getId(), "PG-New@example.com ", "pg password", "192.0.2.2"))
			.isEqualTo(EmailChangeService.RequestResult.SENT);

		assertThat(jdbc.queryForObject("select count(*) from email_change_token where user_id = ?", Integer.class,
				user.getId())).as("only the newest request").isOne();
		assertThat(emailChanges.pendingFor(user.getId())).contains("pg-new@example.com");
		emailChanges.cancel(user.getId());
		assertThat(emailChanges.pendingFor(user.getId())).isEmpty();
		assertThat(emailChanges.confirm("x".repeat(43))).isEmpty();
		emailChanges.clearRequestLimits();
	}

	// The loan queries (nulls last, limit, reminders) and the uniqueness constraints on PostgreSQL.
	@Test
	void loansWorkOnPostgres() {
		AppUser owner = users.save(new AppUser("pg-lender@example.com", "Lender", "{noop}irrelevant"));
		AppUser borrower = users.save(new AppUser("pg-borrower@example.com", "Borrower", "{noop}irrelevant"));
		AppUser other = users.save(new AppUser("pg-other@example.com", "Other", "{noop}irrelevant"));
		GroupForm groupForm = new GroupForm();
		groupForm.setName("Loan club");
		AppGroup group = groupService.create(owner.getId(), groupForm);
		groupService.join(group.getInviteToken(), borrower.getId());
		groupService.join(group.getInviteToken(), other.getId());
		ItemForm itemForm = new ItemForm();
		itemForm.setName("Ladder");
		itemForm.setCategory(Category.TOOL);
		Item ladder = itemService.create(owner.getId(), itemForm);

		Loan loan = loanService.request(ladder.getId(), borrower.getId(), "Weekend");
		Loan otherRequest = loanService.request(ladder.getId(), other.getId(), null);
		loanService.approve(loan.getId(), owner.getId(), LocalDate.now().plusDays(7));
		assertThat(loanService.overview(owner.getId()).lentOut()).extracting(Loan::getId).containsExactly(loan.getId());
		assertThat(loanService.overview(owner.getId()).incomingRequests()).isEmpty();
		assertThat(waitingList.entriesOf(other.getId())).hasSize(1);

		// The reminder job's query and its update of the V4 column.
		LocalDate due = loans.findById(loan.getId()).orElseThrow().getDueDate();
		assertThat(loans.findActiveDueBy(due)).extracting(Loan::getId).containsExactly(loan.getId());
		assertThat(loans.findActiveDueBy(due.minusDays(1))).isEmpty();
		loans.recordReminder(loan.getId(), due.minusDays(1));
		assertThat(loans.findById(loan.getId()).orElseThrow().getLastReminderOn()).isEqualTo(due.minusDays(1));

		// The second request can't be met any more. A second loan made directly, bypassing the service's
		// check, must still be refused by the unique constraint.
		assertThat(loans.findById(otherRequest.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.TAKEN);
		Loan sneaky = Loan.toOutsider(ladder, "Neighbour", LocalDate.now().plusDays(7), Instant.now());
		assertThatThrownBy(() -> loans.saveAndFlush(sneaky)).isInstanceOf(DataIntegrityViolationException.class);

		loanService.markReturned(loan.getId(), owner.getId());
		assertThat(loanService.overview(borrower.getId()).history()).extracting(Loan::getStatus)
			.containsExactly(LoanStatus.RETURNED);

		// V6: a loan to someone outside the app (no borrower row) still shows up in the
		// left-joined queries.
		Loan outside = loanService.lendToOutsider(ladder.getId(), owner.getId(), "Neighbour", LocalDate.now().plusDays(3));
		assertThat(loanService.overview(owner.getId()).lentOut()).extracting(Loan::getBorrowerDisplayName)
			.containsExactly("Neighbour");
		assertThat(loans.findActiveDueBy(LocalDate.now().plusDays(3))).extracting(Loan::getId).contains(outside.getId());
		loanService.markReturned(outside.getId(), owner.getId());
		assertThat(loanService.overview(owner.getId()).history()).extracting(Loan::getBorrowerDisplayName)
			.contains("Neighbour");
		// Name suggestions: group by + order by an aggregate + limit, on PostgreSQL.
		assertThat(loans.findOutsiderNamesOf(owner.getId())).containsExactly("Neighbour");
	}

	// Deleting an account finds its open requests and takes everything with it (on delete cascade),
	// except the loans it returned, which stay without it (V21).
	@Test
	void deletingAnAccountWorksOnPostgres() {
		AppUser owner = users.save(new AppUser("pg-stays@example.com", "Stays", "{noop}irrelevant"));
		AppUser leaver = users.save(new AppUser("pg-leaves@example.com", "Leaves", "{noop}secret"));
		GroupForm groupForm = new GroupForm();
		groupForm.setName("Leaving club");
		AppGroup group = groupService.create(owner.getId(), groupForm);
		groupService.join(group.getInviteToken(), leaver.getId());
		ItemForm itemForm = new ItemForm();
		itemForm.setName("Projector");
		itemForm.setCategory(Category.OTHER);
		Item projector = itemService.create(owner.getId(), itemForm);
		Item tent = itemService.create(leaver.getId(), itemForm);
		Loan fromLeaver = loanService.request(projector.getId(), leaver.getId(), null);
		Loan toLeaver = loanService.request(tent.getId(), owner.getId(), null);
		Item ladder = itemService.create(owner.getId(), itemForm);
		Loan returned = loanService.request(ladder.getId(), leaver.getId(), "It's me");
		loanService.approve(returned.getId(), owner.getId(), LocalDate.now().plusDays(7));
		loanService.markReturned(returned.getId(), owner.getId());

		assertThat(accountDeletion.delete(leaver.getId(), "secret", "192.0.2.1"))
			.isEqualTo(AccountDeletionService.Result.DELETED);

		assertThat(users.findById(leaver.getId())).isEmpty();
		assertThat(loans.findAllById(List.of(fromLeaver.getId(), toLeaver.getId()))).isEmpty();
		assertThat(loanService.overview(owner.getId()).incomingRequests()).isEmpty();
		assertThat(loanService.overview(owner.getId()).history()).singleElement().satisfies(kept -> {
			assertThat(kept.getId()).isEqualTo(returned.getId());
			assertThat(kept.isBorrowerDeleted()).isTrue();
			assertThat(kept.getBorrower()).isNull();
			assertThat(kept.getMessage()).isNull();
		});
		assertThat(loanService.historyOf(ladder.getId(), owner.getId(), 1).loans()).extracting(Loan::getId)
			.containsExactly(returned.getId());
		assertThat(groupService.isMember(group.getId(), owner.getId())).isTrue();
	}

	// Runs `first` in a transaction and `second` in another one meanwhile; `first` commits once
	// `second` waits for one of its locks (or has finished without waiting).
	private <T> T whileUncommitted(Runnable first, Callable<T> second) throws Exception {
		ExecutorService thread = Executors.newSingleThreadExecutor();
		try {
			Future<T> result = transactions.execute(status -> {
				first.run();
				Future<T> running = thread.submit(second);
				Instant giveUp = Instant.now().plusSeconds(20);
				while (!running.isDone() && Instant.now().isBefore(giveUp) && jdbc.queryForObject(
						"select count(*) from pg_stat_activity where wait_event_type = 'Lock'", Integer.class) == 0) {
					Thread.onSpinWait();
				}
				return running;
			});
			return result.get(20, TimeUnit.SECONDS);
		}
		finally {
			thread.shutdownNow();
		}
	}

	// An open request from `borrower` for a thing of `owner`; both are new.
	private Loan openRequest(String name) {
		AppUser owner = users.save(new AppUser("pg-" + name + "-owner@example.com", "Owner", "{noop}irrelevant"));
		AppUser borrower = users.save(new AppUser("pg-" + name + "@example.com", "Borrower", "{noop}secret"));
		GroupForm groupForm = new GroupForm();
		groupForm.setName(name);
		groupService.join(groupService.create(owner.getId(), groupForm).getInviteToken(), borrower.getId());
		ItemForm itemForm = new ItemForm();
		itemForm.setName("Hammer");
		itemForm.setCategory(Category.TOOL);
		loanService.request(itemService.create(owner.getId(), itemForm).getId(), borrower.getId(), null);
		return loanService.overview(owner.getId()).incomingRequests().get(0);
	}

	// The owner must not be told "lent" for a loan that is about to vanish.
	@Test
	void anAccountCantBeDeletedWhileItsRequestIsBeingApprovedOnPostgres() throws Exception {
		Loan loan = openRequest("approve-first");
		Long borrowerId = loan.getBorrower().getId();

		AccountDeletionService.Result result = whileUncommitted(
				() -> loanService.approve(loan.getId(), ownerOf(loan), LocalDate.now().plusDays(7)),
				() -> accountDeletion.delete(borrowerId, "secret", "192.0.2.1"));

		assertThat(result).isEqualTo(AccountDeletionService.Result.BLOCKED);
		assertThat(loans.findById(loan.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.ACTIVE);
	}

	@Test
	void aRequestCantBeApprovedWhileItsAccountIsBeingDeletedOnPostgres() {
		Loan loan = openRequest("delete-first");

		assertThatThrownBy(() -> whileUncommitted(
				() -> accountDeletion.delete(loan.getBorrower().getId(), "secret", "192.0.2.1"),
				() -> loanService.approve(loan.getId(), ownerOf(loan), LocalDate.now().plusDays(7))))
			.hasCauseInstanceOf(LoanRuleException.class)
			.hasMessageContaining("loan.rule.gone");
		assertThat(loans.existsById(loan.getId())).isFalse();
	}

	// Due long after the loans of the other tests, whose reminder queries count what is due soon.
	private Loan activeLoan(String name) {
		Loan loan = openRequest(name);
		return loanService.approve(loan.getId(), ownerOf(loan), LocalDate.now().plusDays(60));
	}

	// V24's columns, table and check, and the queries on them.
	@Test
	void moreTimeAndWaitingWorkOnPostgres() {
		Loan loan = activeLoan("more-time");
		Long owner = ownerOf(loan);
		Long item = loan.getItem().getId();
		AppUser waiting = watcher(loan, "more-time-waiting");

		loanService.askForExtension(loan.getId(), loan.getBorrower().getId(), LocalDate.now().plusDays(62), "Rain");
		assertThat(loanService.openRequestsFor(owner)).isEqualTo(1);
		loanService.acceptExtension(loan.getId(), owner, LocalDate.now().plusDays(62));
		assertThat(loans.findById(loan.getId()).orElseThrow().getDueDate()).isEqualTo(LocalDate.now().plusDays(62));
		assertThatThrownBy(() -> jdbc.update("update loan set extension_status = 'OPEN' where id = ?", loan.getId()))
			.as("open without a date").isInstanceOf(DataIntegrityViolationException.class);
		assertThatThrownBy(() -> jdbc.update("update loan set extension_note = 'x' where id = ?", loan.getId()))
			.as("a note without a proposal").isInstanceOf(DataIntegrityViolationException.class);

		waitingList.join(item, waiting.getId(), null, null);
		assertThat(waitingList.entriesOf(waiting.getId())).singleElement()
			.satisfies(e -> assertThat(e.waiting().getItem().getId()).isEqualTo(item));
		loanService.markReturned(loan.getId(), owner);
	}

	// Without the lock the accept would save the loan as it read it: lent out again.
	@Test
	void aReturnWinsOverAnAcceptThatOverlapsItOnPostgres() {
		Loan loan = activeLoan("return-accept");
		Long owner = ownerOf(loan);
		LocalDate later = LocalDate.now().plusDays(62);
		loanService.askForExtension(loan.getId(), loan.getBorrower().getId(), later, null);

		assertThatThrownBy(() -> whileUncommitted(() -> loanService.markReturned(loan.getId(), owner),
				() -> loanService.acceptExtension(loan.getId(), owner, later)))
			.hasMessageContaining("loan.rule.alreadyBack");
		assertThat(loans.findById(loan.getId()).orElseThrow().getStatus()).isEqualTo(LoanStatus.RETURNED);
	}

	@Test
	void theSecondOfTwoAcceptsIsRefusedOnPostgres() {
		Loan loan = activeLoan("accept-twice");
		Long owner = ownerOf(loan);
		LocalDate later = LocalDate.now().plusDays(62);
		loanService.askForExtension(loan.getId(), loan.getBorrower().getId(), later, null);

		assertThatThrownBy(() -> whileUncommitted(() -> loanService.acceptExtension(loan.getId(), owner, later),
				() -> loanService.acceptExtension(loan.getId(), owner, later)))
			.hasMessageContaining("loan.rule.extensionAnswered");
	}

	// They still see the thing lent out. The review after the return waits for them, or the entry would be
	// added after everyone was told, and wait for nothing.
	@Test
	void nobodyStartsWaitingBehindAReturnOnPostgres() throws Exception {
		Loan loan = activeLoan("return-watch");
		AppUser waiting = watcher(loan, "return-watch-waiting");

		whileUncommitted(() -> loanService.markReturned(loan.getId(), ownerOf(loan)),
				() -> waitingList.join(loan.getItem().getId(), waiting.getId(), null, null));
		await().untilAsserted(() -> assertThat(waitingList.entriesOf(waiting.getId())).singleElement()
			.satisfies(e -> assertThat(e.isTurn()).isTrue()));
	}

	// Both orders: the entry is refused, or removed.
	@Test
	void nobodyWaitsForAnItemTakenOffTheShelfOnPostgres() throws Exception {
		Loan loan = activeLoan("shelf-watch");
		Long item = loan.getItem().getId();
		AppUser waiting = watcher(loan, "shelf-watch-waiting");
		ItemForm hidden = new ItemForm();
		hidden.setName("Hammer");
		hidden.setCategory(Category.TOOL);
		hidden.setAvailable(false);

		whileUncommitted(() -> waitingList.join(item, waiting.getId(), null, null),
				() -> itemService.update(item, ownerOf(loan), hidden));
		assertThat(waitingList.entriesOf(waiting.getId())).isEmpty();

		hidden.setAvailable(true);
		itemService.update(item, ownerOf(loan), hidden);
		hidden.setAvailable(false);
		assertThatThrownBy(() -> whileUncommitted(() -> itemService.update(item, ownerOf(loan), hidden),
				() -> waitingList.join(item, waiting.getId(), null, null)))
			.hasMessageContaining("loan.rule.noSuchItem");
		assertThat(waitingList.entriesOf(waiting.getId())).isEmpty();
	}

	// Someone else in the owner's groups, who can be emailed.
	private AppUser watcher(Loan loan, String name) {
		AppUser user = new AppUser("pg-" + name + "@example.com", "Waiting", "{noop}secret");
		user.markEmailVerified(Instant.now());
		user = users.save(user);
		GroupForm form = new GroupForm();
		form.setName(name);
		groupService.join(groupService.create(ownerOf(loan), form).getInviteToken(), user.getId());
		return user;
	}

	private Long ownerOf(Loan loan) {
		return jdbc.queryForObject("select i.owner_id from item i join loan l on l.item_id = i.id where l.id = ?",
				Long.class, loan.getId());
	}

	// V21 on loans that already exist, in a schema of its own: the app's was migrated while empty.
	@Test
	void deletedBorrowersMigrationKeepsExistingLoansOnPostgres() {
		jdbc.execute("create schema v21");
		String url = postgres.getJdbcUrl();
		DeletedBorrowerMigrationTest.check(new DriverManagerDataSource(
				url + (url.contains("?") ? "&" : "?") + "currentSchema=v21", postgres.getUsername(),
				postgres.getPassword()), "v21");
	}

	@Test
	void groupQueriesWorkOnPostgres() {
		AppUser owner = users.save(new AppUser("pg-owner@example.com", "Owner", "{noop}irrelevant"));
		AppUser friend = users.save(new AppUser("pg-friend@example.com", "Friend", "{noop}irrelevant"));
		GroupForm groupForm = new GroupForm();
		groupForm.setName("Postgres club");
		AppGroup group = groupService.create(owner.getId(), groupForm);
		groupService.join(group.getInviteToken(), friend.getId());
		ItemForm itemForm = new ItemForm();
		itemForm.setName("Tent");
		itemForm.setCategory(Category.OUTDOOR);
		itemService.create(friend.getId(), itemForm);
		ItemForm drillForm = new ItemForm();
		drillForm.setName("Vrtačka");
		drillForm.setCategory(Category.TOOL);
		itemService.create(friend.getId(), drillForm);

		GroupService.GroupPage page = groupService.page(group.getId(), owner.getId());
		assertThat(page.members()).extracting(m -> m.getUser().getDisplayName()).containsExactly("Friend", "Owner");
		assertThat(page.items()).extracting(Item::getName).containsExactly("Tent", "Vrtačka");
		// The filtered page: LIKE with an escape character, the ISBN, and "not exists" for active
		// loans, as generated by the Criteria API, on PostgreSQL.
		GroupService.GroupPage filtered = groupService.page(group.getId(), owner.getId(),
				ItemFilter.parse(" TEN_t% ", "OUTDOOR", "true"));
		assertThat(filtered.items()).isEmpty();
		assertThat(filtered.lendableCount()).isEqualTo(2);
		assertThat(groupService.page(group.getId(), owner.getId(), ItemFilter.parse("ent", "OUTDOOR", "true")).items())
			.extracting(Item::getName).containsExactly("Tent");
		// The folded search_text column (V12), on PostgreSQL.
		assertThat(groupService.page(group.getId(), owner.getId(), ItemFilter.parse("VRTACKA", null, null)).items())
			.extracting(Item::getName).containsExactly("Vrtačka");
		// The stems column (V16), on PostgreSQL.
		assertThat(groupService.page(group.getId(), owner.getId(), ItemFilter.parse("vrtačkou", null, null)).items())
			.extracting(Item::getName).containsExactly("Vrtačka");
		assertThat(groupService.page(group.getId(), owner.getId(), ItemFilter.parse("978-0-441-01359-3", null, null))
			.items()).isEmpty();
		assertThat(groupService.membershipsOf(friend.getId())).hasSize(1);
	}

	// Photos (V25, bytea) and the search on My things: the page, its count and "not exists".
	@Test
	void photosAndMyThingsWorkOnPostgres() throws Exception {
		AppUser owner = users.save(new AppUser("pg-photo@example.com", "Photo", "{noop}secret"));
		ItemForm form = new ItemForm();
		form.setName("Stan");
		form.setCategory(Category.OUTDOOR);
		byte[] png = Files.readAllBytes(Path.of("docs/screenshots/demo-login-1440.png"));
		Item tent = itemService.create(owner.getId(), form, photoConverter.convert(png));
		assertThat(photoSize(tent)).isPositive();
		itemService.update(tent.getId(), owner.getId(), form, photoConverter.convert(png));
		assertThat(photoSize(tent)).isPositive();

		assertThat(itemService.search(owner.getId(), MyThingsFilter.parse("stany", "OUTDOOR", "FREE"), 1).items())
			.extracting(Item::getName).containsExactly("Stan");
		assertThat(itemService.search(owner.getId(), MyThingsFilter.parse(null, null, "LENT"), 5).matching()).isZero();
		assertThat(itemService.search(owner.getId(), MyThingsFilter.parse("\0", null, null), 1).items()).hasSize(1);
		assertThat(itemService.search(owner.getId(), MyThingsFilter.parse("st\0an", null, null), 1).items()).isEmpty();
		assertThat(itemService.search(owner.getId(), MyThingsFilter.NONE, 1).items()).hasSize(1);

		assertThat(accountDeletion.delete(owner.getId(), "secret", "192.0.2.1"))
			.isEqualTo(AccountDeletionService.Result.DELETED);
		assertThat(jdbc.queryForObject("select count(*) from item_photo", Integer.class)).isZero();
	}

	private Integer photoSize(Item item) {
		return jdbc.queryForObject("select length(picture) from item_photo where item_id = ?", Integer.class, item.getId());
	}

	@Test
	void migrationsMatchTheEntitiesAndDataRoundTrips() {
		AppUser owner = users.save(new AppUser("pg@example.com", "Postgres", "{noop}irrelevant"));
		ItemForm form = new ItemForm();
		form.setName("Cordless drill");
		form.setCategory(Category.TOOL);
		itemService.create(owner.getId(), form);

		assertThat(itemService.listOwnedBy(owner.getId()))
			.singleElement()
			.satisfies(item -> {
				assertThat(item.getName()).isEqualTo("Cordless drill");
				assertThat(item.getCategory()).isEqualTo(Category.TOOL);
				assertThat(item.isAvailable()).isTrue();
			});
	}
}
