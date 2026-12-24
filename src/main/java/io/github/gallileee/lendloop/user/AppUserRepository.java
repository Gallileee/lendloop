package io.github.gallileee.lendloop.user;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface AppUserRepository extends JpaRepository<AppUser, Long> {

	Optional<AppUser> findByEmail(String email);

	boolean existsByEmail(String email);

	// Locks the account's row until the transaction ends. Deleting an account and approving its
	// borrow request both start with this, so one waits for the other and then sees its result.
	// It must stay the first lock each of them takes, or they could wait for each other.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select u from AppUser u where u.id = :id")
	Optional<AppUser> findAndLock(Long id);

	// Checked on every logged-in request, so only the one number is loaded.
	@Query("select u.sessionVersion from AppUser u where u.id = :id")
	Optional<Integer> findSessionVersion(Long id);

	// For the "confirm your email" banner on every page.
	boolean existsByIdAndEmailVerifiedAtIsNull(Long id);

	// Whether to show book covers to this user (Settings, off by default).
	boolean existsByIdAndShowBookCoversTrue(Long id);

	// The secret part of the user's calendar link (CalendarService), if they have one.
	@Query("select u.calendarToken from AppUser u where u.id = :id and u.calendarToken is not null")
	Optional<String> findCalendarToken(Long id);

	Optional<AppUser> findByCalendarToken(String calendarToken);

	@Modifying
	@Query("update AppUser u set u.calendarToken = :token where u.id = :id")
	void setCalendarToken(Long id, String token);

	// An account UnconfirmedAccountCleanup may delete: the address was never confirmed, and the
	// account holds nothing anyone would miss (no items, no groups, never borrowed anything).
	String UNUSED_AND_UNCONFIRMED = """
			u.emailVerifiedAt is null
			and not exists (select 1 from Item i where i.owner = u)
			and not exists (select 1 from GroupMember m where m.user = u)
			and not exists (select 1 from Loan l where l.borrower = u)""";

	// Not warned yet, and created at or before `createdBy`.
	@Query("select u.id from AppUser u where u.deletionWarnedAt is null and u.createdAt <= :createdBy and "
			+ UNUSED_AND_UNCONFIRMED + " order by u.id")
	List<Long> findUnusedToWarn(Instant createdBy);

	// Created at or before `createdBy` and warned at or before `warnedBy`.
	@Query("select u.id from AppUser u where u.createdAt <= :createdBy and u.deletionWarnedAt <= :warnedBy and "
			+ UNUSED_AND_UNCONFIRMED + " order by u.id")
	List<Long> findUnusedToDelete(Instant createdBy, Instant warnedBy);

	// Checks the conditions again in the same statement, so an account that was confirmed or got
	// an item since findUnusedToDelete stays. Tokens go with it (on delete cascade).
	@Modifying
	@Query("delete from AppUser u where u.id = :id and u.deletionWarnedAt is not null and "
			+ UNUSED_AND_UNCONFIRMED)
	int deleteIfUnused(Long id);

	// The user deleting their own account (AccountDeletionService checks the rules first). Their
	// items, loans, memberships and tokens go with it (on delete cascade), except the loans
	// LoanService.forgetBorrower has just unlinked.
	@Modifying(flushAutomatically = true, clearAutomatically = true)
	@Query("delete from AppUser u where u.id = :id")
	int deleteAccount(Long id);

	// A warned account that is still going to be deleted (unused and unconfirmed), for the date in
	// the "confirm your email" banner. Checked live, so adding an item hides the date at once,
	// before the next cleanup run forgets the warning.
	@Query("select u from AppUser u where u.id = :id and u.deletionWarnedAt is not null and "
			+ UNUSED_AND_UNCONFIRMED)
	Optional<AppUser> findWarnedAndUnused(Long id);

	// A warned account that was confirmed or started being used is no longer going to be deleted.
	// If it becomes unused again later, it gets a new warning before anything happens.
	@Modifying
	@Query("update AppUser u set u.deletionWarnedAt = null where u.deletionWarnedAt is not null and not ("
			+ UNUSED_AND_UNCONFIRMED + ")")
	int forgetWarningsOfUsedAccounts();
}
