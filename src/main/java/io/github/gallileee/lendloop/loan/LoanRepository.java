package io.github.gallileee.lendloop.loan;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;

// The fetch joins load what the pages show, because they render after the transaction
// has ended (open-in-view is off). The borrower is a LEFT join: a loan to someone outside
// the app, or whose borrower deleted their account, has no borrower row and an inner join would
// drop it.
public interface LoanRepository extends JpaRepository<Loan, Long> {

	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner left join fetch l.borrower
			where l.id = :id""")
	Optional<Loan> findWithParties(Long id);

	// What takes an item now or later: lent out, or reserved. By their first day; what is out has none.
	@Query("""
			select l from Loan l left join fetch l.borrower
			where l.item.id in :itemIds and l.status in ('ACTIVE', 'RESERVED')
			order by case when l.status = 'ACTIVE' then 0 else 1 end, l.startDate, l.id""")
	List<Loan> findTaking(Collection<Long> itemIds);

	// Requests and reservations whose last day is before the given one.
	@Query("select l.id from Loan l where l.status in ('REQUESTED', 'RESERVED') and l.startDate is not null and l.dueDate < :day order by l.id")
	List<Long> findPast(LocalDate day);

	// The same for one person's request for one thing.
	@Query("""
			select l.id from Loan l where l.item.id = :itemId and l.borrower.id = :borrowerId
			and l.status = 'REQUESTED' and l.startDate is not null and l.dueDate < :day""")
	List<Long> findPastRequest(Long itemId, Long borrowerId, LocalDate day);

	// Everyone's open requests for one thing. Their rows are locked already (ItemRepository.lockOpenLoans); the
	// lock here makes sure they are read as they are now.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select l from Loan l where l.item.id = :itemId and l.status = 'REQUESTED' order by l.id")
	List<Loan> findRequestsAndLock(Long itemId);

	// Things with a request that someone else's loan or reservation is in the way of. Not one that is overdue.
	@Query("""
			select distinct r.item.id from Loan r, Loan t
			where r.item.id = t.item.id and r.status = 'REQUESTED' and t.dueDate >= :today
			and (t.borrower.id is null or t.borrower.id <> r.borrower.id)
			and ((r.startDate is null and (t.status = 'ACTIVE' or (t.status = 'RESERVED' and t.startDate <= :today)))
			or (r.startDate is not null and r.dueDate >= :today and r.startDate <= t.dueDate
			and (t.status = 'ACTIVE' or (t.status = 'RESERVED' and r.dueDate >= t.startDate))))
			order by r.item.id""")
	List<Long> findItemIdsWithImpossibleRequests(LocalDate today);

	// Of a thing that isn't lent any more. As Loan.decline does it.
	@Modifying(flushAutomatically = true)
	@Query("""
			update Loan l set l.status = 'DECLINED', l.decidedAt = :now, l.openRequestItemId = null,
			l.openRequestBorrowerId = null where l.item.id = :itemId and l.status = 'REQUESTED'""")
	void declineRequests(Long itemId, Instant now);

	// The recent ones.
	@Query("select l from Loan l where l.item.id = :itemId and l.status = 'REQUESTED' and l.requestedAt > :since")
	List<Loan> findRequestsSince(Long itemId, Instant since);

	// Who still waits for an answer about it.
	@Query("""
			select distinct l.borrower.id from Loan l where l.item.id = :itemId and l.status = 'REQUESTED'
			and (l.startDate is null or l.dueDate >= :today)""")
	List<Long> findRequesterIds(Long itemId, LocalDate today);

	// The rows of everything open that this person has on either side, in the usual order.
	@Query(value = """
			select id from loan where status in ('REQUESTED', 'RESERVED', 'ACTIVE')
			and (borrower_id = :userId or item_id in (select id from item where owner_id = :userId))
			order by id for update""", nativeQuery = true)
	List<Long> lockOpenOf(Long userId);

	// Things this person has asked for or reserved.
	@Query("select l.item.id from Loan l where l.borrower.id = :borrowerId and l.status in ('REQUESTED', 'RESERVED')")
	List<Long> findItemIdsOpenFor(Long borrowerId);

	// Reservations that begin by the given day and that nobody was reminded of (Loan.pickupReminderDueOn).
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner join fetch l.borrower
			where l.status = 'RESERVED' and l.startDate <= :day and l.lastReminderOn is null
			order by l.startDate, l.id""")
	List<Loan> findReservedFrom(LocalDate day);

	@Transactional
	@Modifying
	@Query("update Loan l set l.lastReminderOn = :day where l.id = :id and l.status = 'RESERVED'")
	void recordPickupReminder(Long id, LocalDate day);

	// Whether this is a loan or a request of theirs, on either side. Only the answer is loaded.
	@Query("select count(l) > 0 from Loan l left join l.borrower b where l.id = :id and (b.id = :userId or l.item.owner.id = :userId)")
	boolean concerns(Long id, Long userId);

	// Without joins, because PostgreSQL can't lock the empty side of a left join; findWithParties
	// afterwards loads the rest. It must be the transaction's first read of the loan, so that what
	// was waited for is seen.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select l from Loan l where l.id = :id")
	Optional<Loan> findAndLock(Long id);

	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select l from Loan l where l.item.id = :itemId and l.status = 'ACTIVE'")
	Optional<Loan> findActiveAndLock(Long itemId);

	// Empty for someone else's item and for a loan to someone outside the app.
	@Query("select l.borrower.id from Loan l where l.id = :id and l.item.owner.id = :ownerId")
	Optional<Long> findBorrowerId(Long id, Long ownerId);

	@Query("select l.item.id from Loan l where l.id = :id and l.item.owner.id = :ownerId")
	Optional<Long> findItemId(Long id, Long ownerId);

	// Loans of things I own, in the given statuses.
	@Query("""
			select l from Loan l join fetch l.item i left join fetch l.borrower b
			where i.owner.id = :ownerId and l.status in :statuses
			order by l.dueDate nulls last, l.requestedAt""")
	List<Loan> findForOwner(Long ownerId, Collection<LoanStatus> statuses);

	// Loans where I'm the borrower, in the given statuses.
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner
			where l.borrower.id = :borrowerId and l.status in :statuses
			order by l.dueDate nulls last, l.requestedAt""")
	List<Loan> findForBorrower(Long borrowerId, Collection<LoanStatus> statuses);

	// Finished loans I was part of, newest first.
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner left join fetch l.borrower b
			where (i.owner.id = :userId or b.id = :userId) and l.status in :statuses
			order by l.requestedAt desc
			limit 20""")
	List<Loan> findRecentClosed(Long userId, Collection<LoanStatus> statuses);

	// An item's loans (not requests nobody agreed to), newest first; the id keeps pages stable.
	// The borrowers come along, so a page is one query however many people are on it.
	@Query("""
			select l from Loan l left join fetch l.borrower
			where l.item.id = :itemId and l.status in ('ACTIVE', 'RETURNED')
			order by l.decidedAt desc, l.id desc""")
	List<Loan> findLoansOfItem(Long itemId, Pageable page);

	@Query("select count(l) from Loan l where l.item.id = :itemId and l.status in ('ACTIVE', 'RETURNED')")
	long countLoansOfItem(Long itemId);

	@Query("select l.item.id from Loan l where l.borrower.id = :borrowerId and l.status = 'REQUESTED'")
	List<Long> findItemIdsRequestedBy(Long borrowerId);

	// Open requests and reservations where one of these users is the borrower or the item's owner. They
	// always have a borrower in the app (outside borrowers are lent to directly), so the join is inner.
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner o join fetch l.borrower b
			where l.status in ('REQUESTED', 'RESERVED') and (b.id in :userIds or o.id in :userIds)
			order by l.id""")
	List<Loan> findOpenRequestsInvolving(Collection<Long> userIds);

	// Only their ids, for a caller that locks each before it changes it.
	@Query("""
			select l.id from Loan l
			where l.status in ('REQUESTED', 'RESERVED') and (l.borrower.id in :userIds or l.item.owner.id in :userIds)
			order by l.id""")
	List<Long> findOpenRequestIdsInvolving(Collection<Long> userIds);

	boolean existsByItemIdAndStatus(Long itemId, LoanStatus status);

	boolean existsByItemIdAndBorrowerIdAndStatus(Long itemId, Long borrowerId, LoanStatus status);

	// Active loans that may need a reminder: due by the given day (tomorrow) or earlier.
	// Loan.reminderDueOn decides which of them actually get one.
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner left join fetch l.borrower
			where l.status = 'ACTIVE' and l.dueDate <= :dueBy
			order by l.dueDate, l.id""")
	List<Loan> findActiveDueBy(LocalDate dueBy);

	// Only touches the reminder column, so it can't overwrite a status change (e.g. "returned")
	// made while the email was being sent. Not on a loan returned by then: its borrower may have
	// deleted their account, and nothing about their emails may come back into the row.
	@Transactional
	@Modifying
	@Query("update Loan l set l.lastReminderOn = :day where l.id = :id and l.status = 'ACTIVE'")
	void recordReminder(Long id, LocalDate day);

	// The same for the request email: only this column, so a withdrawal or an answer made while the
	// email was being sent stays. Not mapped as updatable on Loan, so a later save of the loan
	// can't write it back to null either. Not on a loan whose borrower has deleted their account.
	@Transactional
	@Modifying
	@Query("update Loan l set l.ownerEmailedAt = :at where l.id = :id and l.borrowerDeleted = false")
	void recordOwnerEmailed(Long id, Instant at);

	@Query("select l from Loan l where l.borrower.id = :borrowerId and l.status = 'RETURNED'")
	List<Loan> findReturnedBy(Long borrowerId);

	// See LoanService.forgetBorrower. requested_at can't be empty, so it repeats the day of lending.
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("""
			update Loan l set l.borrower = null, l.borrowerDeleted = true, l.message = null,
			l.lastReminderOn = null, l.ownerEmailedAt = null, l.startDate = null, l.reservedAt = null,
			l.requestedAt = :lentOn, l.decidedAt = :lentOn, l.returnedAt = :returnedOn
			where l.id = :id""")
	void forgetBorrower(Long id, Instant lentOn, Instant returnedOn);

	// Names of people outside the app this owner has lent to, most recently used first.
	@Query("""
			select l.borrowerName from Loan l
			where l.item.owner.id = :ownerId and l.borrowerName is not null
			group by l.borrowerName
			order by max(l.requestedAt) desc
			limit 50""")
	List<String> findOutsiderNamesOf(Long ownerId);

	// Owners who chose the daily email (RequestDigestJob) and have open requests they haven't been
	// emailed about yet.
	@Query("""
			select distinct o.id from Loan l join l.item i join i.owner o
			where l.status = 'REQUESTED' and l.ownerEmailedAt is null and o.requestDigest = true
			order by o.id""")
	List<Long> findOwnersForDigest();

	// Those requests of one such owner, in the order they were made.
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner o join fetch l.borrower
			where o.id = :ownerId and l.status = 'REQUESTED' and l.ownerEmailedAt is null and o.requestDigest = true
			order by l.id""")
	List<Loan> findRequestsForDigest(Long ownerId);

	// What waits for this owner's answer: borrow requests, and borrowers asking for more time.
	@Query("""
			select count(l) from Loan l
			where l.item.owner.id = :ownerId and (l.extensionStatus = 'OPEN'
			or (l.status = 'REQUESTED' and (l.dueDate is null or l.dueDate >= :today)))""")
	long countOpenRequestsFor(Long ownerId, LocalDate today);

	// Lent and not yet returned between the user and another account, in either direction. Loans
	// to people outside the app are the owner's own notes and aren't counted.
	@Query("""
			select count(l) from Loan l join l.borrower b where l.status = 'ACTIVE'
			and (b.id = :userId or l.item.owner.id = :userId)""")
	long countActiveWithOtherAccounts(Long userId);
}
