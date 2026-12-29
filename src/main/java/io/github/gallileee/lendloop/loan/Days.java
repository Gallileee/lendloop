package io.github.gallileee.lendloop.loan;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

// Days from the first to the last, both included. The static methods find what is left between days that
// are taken; they know nothing of loans, so they can be tested alone.
public record Days(LocalDate from, LocalDate until) {

	// A request for "now" has no last day. Where one is needed (whose turn it is, what to suggest) it stands
	// for as many days as the owner is offered to lend it for.
	static Days fromNow(LocalDate today) {
		return new Days(today, today.plusDays(LoanService.DEFAULT_LOAN_DAYS));
	}

	public boolean overlaps(Days other) {
		return !from.isAfter(other.until) && !until.isBefore(other.from);
	}

	public boolean covers(Days other) {
		return !from.isAfter(other.from) && !until.isBefore(other.until);
	}

	// How many days there are between the first and the last.
	long span() {
		return ChronoUnit.DAYS.between(from, until);
	}

	// What is left of `range` between the taken days, in order.
	static List<Days> free(Collection<Days> taken, Days range) {
		List<Days> free = new ArrayList<>();
		LocalDate next = range.from();
		for (Days t : taken.stream().sorted(Comparator.comparing(Days::from)).toList()) {
			if (t.from().isAfter(range.until())) {
				break;
			}
			if (t.from().isAfter(next)) {
				free.add(new Days(next, t.from().minusDays(1)));
			}
			if (!t.until().isBefore(next)) {
				next = t.until().plusDays(1);
			}
		}
		if (!next.isAfter(range.until())) {
			free.add(new Days(next, range.until()));
		}
		return free;
	}

	// As many days as wanted, all free, as near to the wanted ones as possible (the earlier of two as near).
	static Optional<Days> nearest(List<Days> free, Days wanted) {
		long span = wanted.span();
		return free.stream().filter(f -> f.span() >= span).flatMap(f -> {
			LocalDate lastStart = f.until().minusDays(span);
			LocalDate start = wanted.from().isBefore(f.from()) ? f.from()
					: wanted.from().isAfter(lastStart) ? lastStart : wanted.from();
			return Stream.of(new Days(start, start.plusDays(span)));
		}).min(Comparator.comparingLong(d -> Math.abs(ChronoUnit.DAYS.between(d.from(), wanted.from()))));
	}

	// The few free days nearest to the wanted ones, in order.
	static List<Days> around(List<Days> free, Days wanted, int count) {
		return free.stream()
			.sorted(Comparator.comparingLong(f -> f.overlaps(wanted) ? 0
					: Math.min(Math.abs(ChronoUnit.DAYS.between(f.until(), wanted.from())),
							Math.abs(ChronoUnit.DAYS.between(wanted.until(), f.from())))))
			.limit(count)
			.sorted(Comparator.comparing(Days::from))
			.toList();
	}
}
