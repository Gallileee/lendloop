package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.gallileee.lendloop.group.GroupNotFoundException;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.group.MemberNotFoundException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

// Random things people do with one item, and what has to be true after each. Used step by step on H2
// (WaitingListModelTest) and by several threads at once on PostgreSQL (WaitingListPostgresTest).
public class LendingModel {

	private final LoanService loanService;
	private final LoanRepository loans;
	private final WaitingList list;
	private final WaitingTurns turns;
	private final WaitingRepository waiting;
	private final JdbcTemplate jdbc;
	private final GroupService groups;
	private final Long group;
	private final Long item;
	private final Long owner;
	private final List<Long> people;
	private final LocalDate today = LocalDate.now();

	// Each turn that was seen, so they can be compared with the emails.
	public final Set<String> turnsSeen = new HashSet<>();

	public LendingModel(ApplicationContext app, Long group, Long item, Long owner, List<Long> people) {
		this.loanService = app.getBean(LoanService.class);
		this.loans = app.getBean(LoanRepository.class);
		this.list = app.getBean(WaitingList.class);
		this.turns = app.getBean(WaitingTurns.class);
		this.waiting = app.getBean(WaitingRepository.class);
		this.jdbc = app.getBean(JdbcTemplate.class);
		this.groups = app.getBean(GroupService.class);
		this.group = group;
		this.item = item;
		this.owner = owner;
		this.people = people;
	}

	// Whether it was allowed; refusals are part of the game.
	public boolean step(Random random) {
		Long person = people.get(random.nextInt(people.size()));
		LocalDate from = today.plusDays(random.nextInt(25));
		LocalDate until = from.plusDays(random.nextInt(8));
		boolean now = random.nextInt(3) == 0;
		try {
			switch (random.nextInt(19)) {
				case 0, 1, 2, 3 -> loanService.request(item, person, "please", now ? null : from, now ? null : until);
				case 4, 5, 6 -> list.join(item, person, now ? null : from, now ? null : until);
				case 7, 8 -> with(random, "REQUESTED", id -> loanService.approve(id, owner, today.plusDays(random.nextInt(12))));
				case 9 -> with(random, "RESERVED", id -> loanService.handOver(id, owner));
				case 10, 11 -> with(random, "ACTIVE", id -> loanService.markReturned(id, owner));
				case 12 -> with(random, "RESERVED", id -> loanService.callOff(id, owner));
				case 13 -> {
					if (random.nextBoolean()) {
						with(random, "REQUESTED", id -> loanService.decline(id, owner));
					}
					else {
						with(random, "REQUESTED", id -> loanService.cancel(id, borrowerOf(id)));
					}
				}
				case 14 -> {
					if (random.nextBoolean()) {
						loanService.lendToOutsider(item, owner, "Grandma", until);
					}
					else {
						with(random, "ACTIVE", id -> {
							Long borrower = borrowerOf(id);
							if (borrower != null) {
								loanService.askForExtension(id, borrower, until, null);
								loanService.acceptExtension(id, owner, until);
							}
						});
					}
				}
				case 16 -> {
					if (random.nextBoolean()) {
						groups.leave(group, person);
					}
					else {
						groups.removeMember(group, owner, person);
					}
				}
				case 17, 18 -> groups.join(jdbc.queryForObject("select invite_token from app_group where id = ?", String.class, group), person);
				default -> {
					List<Long> mine = waiting.findByUser(person).stream().map(Waiting::getId).toList();
					if (!mine.isEmpty()) {
						Long entry = mine.get(random.nextInt(mine.size()));
						if (random.nextInt(4) == 0) {
							list.leave(entry, person);
						}
						else {
							loanService.requestInstead(entry, person, null, null);
						}
					}
				}
			}
			return true;
		}
		// The last: joined twice at once.
		catch (LoanRuleException | GroupNotFoundException | MemberNotFoundException | DataIntegrityViolationException e) {
			return false;
		}
	}

	// A day later, for turns and for requests nobody answered.
	public void aDayPasses() {
		jdbc.update("update waiting set turn_until = ? where item_id = ? and turn_until is not null",
				Timestamp.from(Instant.now().minusSeconds(1)), item);
		jdbc.update("update loan set requested_at = ? where item_id = ? and status = 'REQUESTED'",
				Timestamp.from(Instant.now().minusSeconds(90_000)), item);
	}

	public static void moveOn(ApplicationContext app, Long itemId) {
		app.getBean(WaitingTurns.class).moveOn(itemId);
	}

	private interface Action {

		void on(Long loanId);
	}

	private void with(Random random, String status, Action action) {
		List<Long> ids = jdbc.queryForList("select id from loan where item_id = ? and status = ? order by id", Long.class, item, status);
		if (!ids.isEmpty()) {
			action.on(ids.get(random.nextInt(ids.size())));
		}
	}

	private Long borrowerOf(Long loanId) {
		return jdbc.queryForList("select borrower_id from loan where id = ?", Long.class, loanId).get(0);
	}

	public void check(String when) {
		String together = """
				exists (select 1 from group_member a join group_member b on a.group_id = b.group_id
				where a.user_id = x.%s and b.user_id = ?)""";
		assertThat(jdbc.queryForObject("select count(*) from waiting x where item_id = ? and not " + together.formatted("user_id"),
				Long.class, item, owner)).as(when + ": in line without a shared group").isZero();
		assertThat(jdbc.queryForObject("select count(*) from loan x where item_id = ? and status in ('REQUESTED', 'RESERVED') and not "
				+ together.formatted("borrower_id"), Long.class, item, owner)).as(when + ": asked without a shared group").isZero();
		turns.moveOn(item);
		// Another thread may still be sending one.
		await().pollDelay(Duration.ZERO).untilAsserted(() -> assertThat(jdbc.queryForObject(
				"select count(*) from waiting where item_id = ? and turn_until is not null and told_at is null", Long.class, item))
			.as(when + ": a turn nobody was told of").isZero());
		List<Loan> taking = loans.findTaking(List.of(item));
		for (Loan a : taking) {
			for (Loan b : taking) {
				assertThat(a.getId().equals(b.getId()) || b.getStatus() == LoanStatus.ACTIVE
						|| !a.takes(b.getStartDate(), b.getDueDate(), today)).as(when + ": two people have it on one day").isTrue();
			}
		}
		assertThat(taking.stream().filter(l -> l.getStatus() == LoanStatus.ACTIVE).count()).as(when).isLessThanOrEqualTo(1);

		Instant dayAgo = Instant.now().minusSeconds(86_400);
		List<Loan> requests = jdbc.queryForList("select id from loan where item_id = ? and status = 'REQUESTED' order by id", Long.class, item).stream()
			.map(id -> loans.findWithParties(id).orElseThrow()).toList();
		for (Loan request : requests) {
			assertThat(Waiting.insteadOf(request).isFree(taking.stream()
				.filter(l -> !l.isBorrowedBy(request.getBorrower().getId())).toList(), today))
				.as(when + ": an open request that someone else's loan is in the way of").isTrue();
		}

		List<Waiting> line = waiting.findLine(List.of(item));
		Instant now = Instant.now();
		for (int i = 0; i < line.size(); i++) {
			Waiting w = line.get(i);
			Days wanted = w.wanted(today);
			if (w.hasTurn(now)) {
				turnsSeen.add(w.getId() + " " + w.getTurnUntil());
				assertThat(w.isFree(taking, today)).as(when + ": a turn for days that are taken").isTrue();
				assertThat(w.getToldAt()).as(when + ": a turn nobody was told of").isNotNull();
				assertThat(line.stream().filter(o -> o != w && o.hasTurn(now)).noneMatch(o -> o.wanted(today).overlaps(wanted)))
					.as(when + ": two turns for one day").isTrue();
			}
			else if (w.isFree(taking, today)) {
				boolean reason = line.stream().filter(o -> o.hasTurn(now)).anyMatch(o -> o.wanted(today).overlaps(wanted))
						|| line.subList(0, i).stream().anyMatch(o -> o.isFree(taking, today) && o.wanted(today).overlaps(wanted))
						|| requests.stream().anyMatch(r -> r.getRequestedAt().isAfter(dayAgo)
								&& Waiting.insteadOf(r).wanted(today).overlaps(wanted));
				assertThat(reason).as(when + ": free, and nobody was told").isTrue();
			}
		}
	}

	public long count(String status) {
		return jdbc.queryForObject("select count(*) from loan where item_id = ? and status = ?", Long.class, item, status);
	}
}
