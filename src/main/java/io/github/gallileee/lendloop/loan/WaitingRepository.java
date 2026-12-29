package io.github.gallileee.lendloop.loan;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

// Entries of an item are only added and given turns with the item's row locked.
public interface WaitingRepository extends JpaRepository<Waiting, Long> {

	// Whoever left the owner's groups isn't in the line any more, even if the entry is still there: leaving
	// deletes it, and deleteStrangers whatever slipped through.
	String SHARED = """
			exists (select 1 from GroupMember a, GroupMember b where a.group.id = b.group.id
			and a.user.id = w.user.id and b.user.id = w.item.owner.id)""";

	// Everyone who waits for these items, in line.
	@Query("select w from Waiting w join fetch w.user where w.item.id in :itemIds and " + SHARED + " order by w.since, w.id")
	List<Waiting> findLine(Collection<Long> itemIds);

	@Query("select w from Waiting w join fetch w.user join fetch w.item i join fetch i.owner where w.id = :id and " + SHARED)
	Optional<Waiting> findWithParties(Long id);

	@Query("select w from Waiting w join fetch w.item i join fetch i.owner where w.user.id = :userId and " + SHARED
			+ " order by w.since, w.id")
	List<Waiting> findByUser(Long userId);

	@Query("select distinct w.item.id from Waiting w order by w.item.id")
	List<Long> findItemIds();

	@Query("select count(w) from Waiting w where w.user.id = :userId and w.turnUntil > :now and " + SHARED)
	long countTurns(Long userId, Instant now);

	// Items that one of these users waits for, or that are theirs and waited for.
	@Query("""
			select distinct w.item.id from Waiting w
			where w.user.id in :userIds or w.item.owner.id in :userIds order by w.item.id""")
	List<Long> findItemIdsInvolving(Collection<Long> userIds);

	@Modifying
	@Query("delete from Waiting w where w.item.id = :itemId and not " + SHARED)
	int deleteStrangers(Long itemId);

	@Query("select w.item.id from Waiting w where w.id = :id")
	Optional<Long> findItemId(Long id);

	// Who waits for the things of one owner.
	@Query("select w from Waiting w join fetch w.item i where i.owner.id = :ownerId order by w.id")
	List<Waiting> findForThingsOf(Long ownerId);

	@Query("select distinct w.user.id from Waiting w where w.item.id = :itemId")
	List<Long> findUserIds(Long itemId);

	@Modifying
	@Query("delete from Waiting w where w.id = :id and w.user.id = :userId")
	int deleteOwn(Long id, Long userId);

	@Modifying
	@Query("delete from Waiting w where w.item.id = :itemId and w.user.id = :userId and w.startDate is null")
	int deleteForNow(Long itemId, Long userId);

	@Modifying
	@Query("delete from Waiting w where w.id in :ids")
	void deleteByIds(Collection<Long> ids);

	@Modifying
	@Query("delete from Waiting w where w.item.id = :itemId")
	void deleteByItemId(Long itemId);

	// The days have passed, or the turn has: they were told until when they have it.
	@Modifying
	@Query("""
			delete from Waiting w where w.item.id = :itemId
			and (w.dueDate < :today or (w.toldAt is not null and w.turnUntil <= :now))""")
	void deleteOver(Long itemId, LocalDate today, Instant now);

	// A turn that passed before anyone was told of it (the server stopped in between) doesn't count: they get
	// another. But they had their day in which others had to wait, so nobody waits for that one.
	@Modifying
	@Query("""
			update Waiting w set w.turnUntil = null, w.claimedAt = null, w.untoldSince = coalesce(w.untoldSince, :now)
			where w.item.id = :itemId and w.toldAt is null and w.turnUntil <= :now""")
	void forgetUntoldTurns(Long itemId, Instant now);

	@Modifying
	@Query("update Waiting w set w.turnUntil = :until, w.toldAt = null, w.claimedAt = null where w.id = :id")
	int giveTurn(Long id, Instant until);

	// Someone else got the thing.
	@Modifying
	@Query("update Waiting w set w.turnUntil = null, w.toldAt = null, w.claimedAt = null where w.id in :ids")
	void takeTurns(Collection<Long> ids);

	// Whoever gets 1 sends the email about this turn; nobody else does, unless nothing has come of it for long
	// (claimed before `stale`).
	@Modifying
	@Query("""
			update Waiting w set w.claimedAt = :now where w.id = :id and w.toldAt is null and w.turnUntil > :now
			and (w.claimedAt is null or w.claimedAt < :stale)""")
	int claimEmail(Long id, Instant now, Instant stale);

	@Modifying
	@Query("update Waiting w set w.toldAt = :now, w.untoldSince = null where w.id = :id and w.toldAt is null and w.turnUntil is not null")
	void recordTold(Long id, Instant now);

	@Modifying
	@Query("""
			update Waiting w set w.turnUntil = null, w.toldAt = null, w.claimedAt = :now,
			w.untoldSince = coalesce(w.untoldSince, :now) where w.id = :id""")
	void recordFailure(Long id, Instant now);
}
