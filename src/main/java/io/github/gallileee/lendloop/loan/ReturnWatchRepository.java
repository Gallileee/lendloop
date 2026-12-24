package io.github.gallileee.lendloop.loan;

import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface ReturnWatchRepository extends JpaRepository<ReturnWatch, Long> {

	boolean existsByItemIdAndUserId(Long itemId, Long userId);

	// In the order they asked. Entries for one item are added one at a time (ReturnWatches.watch
	// holds the loan's lock), so the ids are in that order.
	@Query("select w.user.id from ReturnWatch w where w.item.id = :itemId order by w.id")
	List<Long> findUserIdsWaitingFor(Long itemId);

	@Query("select w.item.id from ReturnWatch w where w.user.id = :userId")
	List<Long> findItemIdsWatchedBy(Long userId);

	// Entries where one of these users is waiting or owns the item.
	@Query("""
			select w from ReturnWatch w join fetch w.item i
			where w.user.id in :userIds or i.owner.id in :userIds""")
	List<ReturnWatch> findInvolving(Collection<Long> userIds);

	@Modifying
	@Query("delete from ReturnWatch w where w.item.id = :itemId")
	void deleteByItemId(Long itemId);

	@Modifying
	@Query("delete from ReturnWatch w where w.item.id = :itemId and w.user.id = :userId")
	void deleteByItemIdAndUserId(Long itemId, Long userId);
}
