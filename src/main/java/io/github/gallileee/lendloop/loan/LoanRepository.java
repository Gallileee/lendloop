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

	@Query("select l from Loan l left join fetch l.borrower where l.item.id in :itemIds and l.status = 'ACTIVE'")
	List<Loan> findActiveForItems(Collection<Long> itemIds);

	@Query("select l.item.id from Loan l where l.borrower.id = :borrowerId and l.status = 'REQUESTED'")
	List<Long> findItemIdsRequestedBy(Long borrowerId);

	// Open requests where one of these users is the borrower or the item's owner. Requests always
	// have a borrower in the app (outside borrowers are lent to directly), so the join is inner.
	@Query("""
			select l from Loan l join fetch l.item i join fetch i.owner o join fetch l.borrower b
			where l.status = 'REQUESTED' and (b.id in :userIds or o.id in :userIds)
			order by l.id""")
	List<Loan> findOpenRequestsInvolving(Collection<Long> userIds);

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
			l.lastReminderOn = null, l.ownerEmailedAt = null,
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
			where l.item.owner.id = :ownerId and (l.status = 'REQUESTED' or l.extensionStatus = 'OPEN')""")
	long countOpenRequestsFor(Long ownerId);

	// Lent and not yet returned between the user and another account, in either direction. Loans
	// to people outside the app are the owner's own notes and aren't counted.
	@Query("""
			select count(l) from Loan l join l.borrower b where l.status = 'ACTIVE'
			and (b.id = :userId or l.item.owner.id = :userId)""")
	long countActiveWithOtherAccounts(Long userId);
}
