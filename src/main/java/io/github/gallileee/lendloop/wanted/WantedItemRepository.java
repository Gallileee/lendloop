package io.github.gallileee.lendloop.wanted;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface WantedItemRepository extends JpaRepository<WantedItem, Long> {

	// What a group is being asked for on a day, newest first.
	@Query("""
			select w from WantedItem w join fetch w.asker
			where w.group.id = :groupId and w.neededUntil >= :today order by w.id desc""")
	List<WantedItem> findOpenInGroup(Long groupId, LocalDate today);

	// Everything someone is asking for on a day, in all their groups.
	@Query("select w from WantedItem w where w.asker.id = :askerId and w.neededUntil >= :today")
	List<WantedItem> findOpenBy(Long askerId, LocalDate today);

	// Only what this user may answer: still open, someone else's, in a group they are in.
	@Query("""
			select w from WantedItem w join fetch w.asker join fetch w.group g
			where w.id = :id and w.neededUntil >= :today and w.asker.id <> :userId
			and exists (select 1 from GroupMember m where m.group = g and m.user.id = :userId)""")
	Optional<WantedItem> findToAnswer(Long id, Long userId, LocalDate today);

	// Locks the row until the transaction ends. No joins: PostgreSQL would lock the joined rows too.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select w from WantedItem w where w.id = :id")
	Optional<WantedItem> findAndLock(Long id);

	Optional<WantedItem> findByIdAndGroupId(Long id, Long groupId);

	// One statement, so a second click deletes nothing instead of failing. Answers go along (cascade).
	@Modifying
	@Query("delete from WantedItem w where w.id = :id")
	int deleteOne(Long id);

	@Modifying
	@Query("delete from WantedItem w where w.neededUntil < :today")
	int deleteExpired(LocalDate today);
}
