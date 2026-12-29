package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.verify;

import io.github.gallileee.lendloop.item.Category;
import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.user.AppUser;
import jakarta.mail.internet.MimeMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;

// Random lending of one tent among five people (LendingModel): nobody asks in vain without hearing of it, and
// nobody hears twice.
class WaitingListModelTest extends LoanFriends {

	@Autowired
	ApplicationContext app;

	@ParameterizedTest
	@ValueSource(longs = {1, 2, 3, 4})
	void nobodyIsLeftInTheDark(long seed) {
		List<Long> people = new ArrayList<>(List.of(sam.getId(), kim.getId()));
		for (String name : List.of("Lee", "Max", "Joe")) {
			AppUser person = person(name);
			groupService.join(flat.getInviteToken(), person.getId());
			people.add(person.getId());
		}
		Item tent = items.save(new Item(alex, "Tent", null, Category.OUTDOOR, true));
		LendingModel model = new LendingModel(app, flat.getId(), tent.getId(), alex.getId(), people);
		Random random = new Random(seed);
		int done = 0;
		for (int step = 0; step < 700; step++) {
			if (random.nextInt(12) == 0) {
				model.aDayPasses();
			}
			done += model.step(random) ? 1 : 0;
			model.check("seed " + seed + ", step " + step);
		}
		assertThat(done).as("steps that did something").isGreaterThan(150);
		assertThat(model.count("TAKEN")).isGreaterThan(3);
		assertThat(model.turnsSeen).hasSizeGreaterThan(10);

		ArgumentCaptor<MimeMessage> mail = ArgumentCaptor.forClass(MimeMessage.class);
		// Some are sent in the background. The captor comes after the wait, or it would collect each mail again
		// with every look.
		verify(mailSender, after(500).atLeast(1)).send(any(MimeMessage.class));
		verify(mailSender, atLeast(1)).send(mail.capture());
		List<String> subjects = mail.getAllValues().stream().map(m -> new LoanReminderTests.Sent(m).getSubject()).toList();
		assertThat(subjects.stream().filter("Someone else got “Tent”"::equals).count()).as("one email per closed request")
			.isEqualTo(model.count("TAKEN"));
		assertThat(subjects.stream().filter(s -> s.contains("it's your turn")).count()).as("one email per turn")
			.isEqualTo(model.turnsSeen.size());
	}
}
