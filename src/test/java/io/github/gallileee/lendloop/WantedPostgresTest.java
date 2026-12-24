package io.github.gallileee.lendloop;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.gallileee.lendloop.group.AppGroup;
import io.github.gallileee.lendloop.group.GroupForm;
import io.github.gallileee.lendloop.group.GroupNotFoundException;
import io.github.gallileee.lendloop.group.GroupService;
import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.ItemForm;
import io.github.gallileee.lendloop.item.ItemService;
import io.github.gallileee.lendloop.security.AccountDeletionService;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.wanted.WantedForm;
import io.github.gallileee.lendloop.wanted.WantedItems;
import io.github.gallileee.lendloop.wanted.WantedNotFoundException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

// "Does anyone have…?" (V26) on real PostgreSQL: the queries, and two things happening at once.
@Testcontainers(disabledWithoutDocker = true)
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class WantedPostgresTest {

	@Autowired
	AppUserRepository users;

	@Autowired
	GroupService groups;

	@Autowired
	ItemService items;

	@Autowired
	WantedItems wanted;

	@Autowired
	AccountDeletionService accountDeletion;

	@Autowired
	TransactionTemplate transactions;

	@Autowired
	JdbcTemplate jdbc;

	Long asker;
	Long friend;
	Long group;

	@BeforeEach
	void twoFriends() {
		String unique = "@" + System.nanoTime() + ".example.com";
		friend = users.save(new AppUser("friend" + unique, "Friend", "{noop}secret")).getId();
		asker = users.save(new AppUser("asker" + unique, "Asker", "{noop}secret")).getId();
		GroupForm form = new GroupForm();
		form.setName("Wanted club");
		AppGroup created = groups.create(friend, form);
		groups.join(created.getInviteToken(), asker);
		group = created.getId();
	}

	private void ask(String title) {
		WantedForm form = new WantedForm();
		form.setTitle(title);
		form.setNeededUntil(LocalDate.now().plusDays(3));
		wanted.ask(group, asker, form);
	}

	private Long question() {
		ask("Stove");
		return wanted.board(group, asker).questions().get(0).id();
	}

	private WantedItems.Answered answer(Long id) {
		ItemForm form = new ItemForm();
		form.setName("Primus");
		form.setCategory(Category.OUTDOOR);
		return wanted.answer(id, friend, "Primus", () -> items.create(friend, form));
	}

	// `second` runs while `first` hasn't committed; that happens once `second` waits for a lock.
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

	private long count(String sql, Object... args) {
		return jdbc.queryForObject("select count(*) from " + sql, Long.class, args);
	}

	@Test
	void askingAnsweringAndClosing() {
		Long id = question();
		Long item = answer(id).item().getId();
		assertThat(wanted.board(group, asker).questions()).singleElement().satisfies(q -> {
			assertThat(q.mine()).isTrue();
			assertThat(q.offers()).extracting(WantedItems.Offer::itemId).containsExactly(item);
		});
		items.delete(item, friend);
		assertThat(count("wanted_answer where wanted_id = ? and item_id is null", id)).isEqualTo(1);
		jdbc.update("update wanted_item set needed_until = ? where id = ?", LocalDate.now().minusDays(1), id);
		assertThat(wanted.board(group, asker).questions()).isEmpty();
		wanted.deleteExpired();
		assertThat(count("wanted_item where id = ?", id)).isZero();
		assertThat(wanted.close(group, id, asker)).isFalse();
	}

	@Test
	void twoClicksOnTheItemFormAreOneItem() throws Exception {
		Long id = question();
		Long[] first = new Long[1];
		Long second = whileUncommitted(() -> first[0] = answer(id).item().getId(), () -> answer(id).item().getId());
		assertThat(second).isEqualTo(first[0]);
		assertThat(count("item where owner_id = ?", friend)).isEqualTo(1);
		assertThat(count("wanted_answer where wanted_id = ?", id)).isEqualTo(1);
	}

	@Test
	void twoClicksOnAskAreOneQuestion() throws Exception {
		whileUncommitted(() -> ask("Boat"), () -> {
			ask("Boat");
			return null;
		});
		assertThat(count("wanted_item where asker_id = ?", asker)).isEqualTo(1);
	}

	@Test
	void anAnswerToAQuestionBeingTakenBackSavesNothing() {
		Long id = question();
		assertThatThrownBy(() -> whileUncommitted(() -> wanted.close(group, id, asker), () -> answer(id)))
			.hasCauseInstanceOf(WantedNotFoundException.class);
		assertThat(count("item where owner_id = ?", friend)).isZero();
	}

	// The foreign key to the membership: a question can't slip in behind someone who is leaving.
	@Test
	void askingWhileLeavingLeavesNothingBehind() {
		assertThatThrownBy(() -> whileUncommitted(() -> groups.leave(group, asker), () -> {
			ask("Boat");
			return null;
		})).satisfies(e -> assertThat(e.getCause()).isInstanceOfAny(DataIntegrityViolationException.class,
				GroupNotFoundException.class));
		assertThat(count("wanted_item where asker_id = ?", asker)).isZero();
	}

	@Test
	void leavingWhileAskingTakesTheQuestionAlong() throws Exception {
		whileUncommitted(() -> ask("Boat"), () -> groups.leave(group, asker));
		assertThat(count("wanted_item where asker_id = ?", asker)).isZero();
	}

	@Test
	void theAskersAccountCanGoWhileSomeoneAnswers() throws Exception {
		Long id = question();
		assertThat(whileUncommitted(() -> answer(id), () -> accountDeletion.delete(asker, "secret", "192.0.2.9")))
			.isEqualTo(AccountDeletionService.Result.DELETED);
		assertThat(count("wanted_item where id = ?", id)).isZero();
		assertThat(count("item where owner_id = ?", friend)).as("the friend keeps the item").isEqualTo(1);
	}
}
