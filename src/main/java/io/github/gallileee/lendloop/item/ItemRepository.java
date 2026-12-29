package io.github.gallileee.lendloop.item;

import jakarta.persistence.LockModeType;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface ItemRepository extends JpaRepository<Item, Long>, JpaSpecificationExecutor<Item> {

	List<Item> findByOwnerIdOrderByNameAsc(Long ownerId);

	long countByOwnerId(Long ownerId);

	// Looks an item up only among the owner's items, so another user's id behaves like a missing one.
	Optional<Item> findByIdAndOwnerId(Long id, Long ownerId);

	// With the owner loaded, for callers that show the owner's name after the transaction.
	@Query("select i from Item i join fetch i.owner where i.id = :id")
	Optional<Item> findWithOwnerById(Long id);

	// The row is locked until the transaction ends, so the item can't change meanwhile.
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select i from Item i where i.id = :id")
	Optional<Item> findAndLock(Long id);

	@Query("select count(l) > 0 from Loan l where l.item.id = :itemId and l.status = 'ACTIVE'")
	boolean isLentOut(Long itemId);

	@Query("select count(l) > 0 from Loan l where l.item.id = :itemId and l.status = 'RESERVED' and l.dueDate >= :today")
	boolean isReserved(Long itemId, LocalDate today);

	// As it is now, also when the item was loaded before its row was locked.
	@Query("select i.available from Item i where i.id = :id")
	Optional<Boolean> findAvailable(Long id);

	@Query("select i.owner.id from Item i where i.id = :id")
	Optional<Long> findOwnerId(Long id);

	// The rows of a person's things and of those they wait for, in the usual order.
	@Query(value = """
			select id from item where owner_id = :userId or id in (select item_id from waiting where user_id = :userId)
			order by id for update""", nativeQuery = true)
	List<Long> lockOf(Long userId);

	// Only their rows: as entities they would be in the way of deleting their item.
	@Query(value = """
			select id from loan where item_id = :itemId and status in ('REQUESTED', 'RESERVED', 'ACTIVE')
			order by id for update""", nativeQuery = true)
	List<Long> lockOpenLoans(Long itemId);
}
