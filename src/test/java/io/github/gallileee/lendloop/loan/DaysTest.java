package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class DaysTest {

	private static final LocalDate START = LocalDate.of(2027, 1, 1);

	private static Days days(int from, int until) {
		return new Days(START.plusDays(from), START.plusDays(until));
	}

	@Test
	void whatIsLeftBetweenTakenDays() {
		assertThat(Days.free(List.of(days(20, 30), days(5, 9), days(10, 10)), days(0, 40)))
			.containsExactly(days(0, 4), days(11, 19), days(31, 40));
		assertThat(Days.free(List.of(days(0, 40)), days(0, 40))).isEmpty();
		assertThat(Days.free(List.of(days(-5, 2), days(39, 50)), days(0, 40))).containsExactly(days(3, 38));
	}

	@Test
	void theNearestDaysThatAreLongEnough() {
		List<Days> free = List.of(days(0, 4), days(11, 19), days(31, 60));
		assertThat(Days.nearest(free, days(18, 22))).contains(days(15, 19));
		assertThat(Days.nearest(free, days(18, 30))).contains(days(31, 43));
		assertThat(Days.nearest(free, days(0, 100))).isEmpty();
		assertThat(Days.around(free, days(20, 25), 2)).containsExactly(days(11, 19), days(31, 60));
	}

	// Against looking at every day.
	@Test
	void theSameAsCountingDayByDay() {
		Random random = new Random(7);
		for (int run = 0; run < 2000; run++) {
			List<Days> taken = new ArrayList<>();
			for (int i = random.nextInt(5); i > 0; i--) {
				int from = random.nextInt(35) - 3;
				taken.add(days(from, from + random.nextInt(8)));
			}
			Days range = days(0, 30);
			List<Days> free = Days.free(taken, range);
			int span = random.nextInt(10);
			int wantedFrom = random.nextInt(25);
			for (int day = 0; day <= 30; day++) {
				Days one = days(day, day);
				assertThat(free.stream().anyMatch(one::overlaps)).isEqualTo(taken.stream().noneMatch(one::overlaps));
			}
			var starts = IntStream.rangeClosed(0, 30 - span)
				.filter(s -> taken.stream().noneMatch(days(s, s + span)::overlaps))
				.map(s -> Math.abs(s - wantedFrom)).min();
			var nearest = Days.nearest(free, days(wantedFrom, wantedFrom + span));
			assertThat(nearest.isPresent()).isEqualTo(starts.isPresent());
			nearest.ifPresent(n -> {
				assertThat(taken.stream().noneMatch(n::overlaps)).isTrue();
				assertThat(Math.abs(n.from().toEpochDay() - START.plusDays(wantedFrom).toEpochDay())).isEqualTo(starts.getAsInt());
			});
		}
	}
}
