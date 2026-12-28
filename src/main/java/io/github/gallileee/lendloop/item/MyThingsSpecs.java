package io.github.gallileee.lendloop.item;

import io.github.gallileee.lendloop.group.GroupItemSpecs;
import io.github.gallileee.lendloop.item.MyThingsFilter.State;
import io.github.gallileee.lendloop.loan.Loan;
import io.github.gallileee.lendloop.loan.LoanStatus;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.time.LocalDate;
import org.springframework.data.jpa.domain.Specification;

// The query behind My things. The text is matched the way the group page does it.
final class MyThingsSpecs {

	private MyThingsSpecs() {
	}

	static Specification<Item> ownedBy(Long ownerId) {
		return (item, query, cb) -> cb.equal(item.get("owner").get("id"), ownerId);
	}

	static Specification<Item> matching(MyThingsFilter filter, LocalDate today) {
		Specification<Item> what = GroupItemSpecs.matching(filter.what(), today);
		return filter.state() == null ? what : what.and(in(filter.state(), today));
	}

	private static Specification<Item> in(State state, LocalDate today) {
		return switch (state) {
			case FREE -> Specification.not(GroupItemSpecs.takenToday(today)).and((item, query, cb) -> cb.isTrue(item.get("available")));
			case LENT -> lentOut();
			case NOT_LENDING -> (item, query, cb) -> cb.isFalse(item.get("available"));
		};
	}

	private static Specification<Item> lentOut() {
		return (item, query, cb) -> {
			Subquery<Long> activeLoans = query.subquery(Long.class);
			Root<Loan> loan = activeLoans.from(Loan.class);
			activeLoans.select(loan.get("id"))
				.where(cb.equal(loan.get("item"), item), cb.equal(loan.get("status"), LoanStatus.ACTIVE));
			return cb.exists(activeLoans);
		};
	}
}
