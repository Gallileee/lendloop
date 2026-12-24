package io.github.gallileee.lendloop.wanted;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

interface WantedAnswerRepository extends JpaRepository<WantedAnswer, Long> {

	// The item is one the group can see now: its owner is still a member and still lends it.
	String VISIBLE = """
			i.available = true
			and exists (select 1 from GroupMember m where m.group = w.group and m.user = i.owner)""";

	@Query("""
			select a from WantedAnswer a join fetch a.wanted w join fetch a.item i join fetch i.owner
			where w.id in :wantedIds and\s""" + VISIBLE + " order by a.id")
	List<WantedAnswer> findVisible(Collection<Long> wantedIds);

	// With everything the email needs; empty when there is nothing to write about any more.
	@Query("""
			select a from WantedAnswer a join fetch a.wanted w join fetch w.asker join fetch w.group
			join fetch a.item i join fetch i.owner where a.id = :id and\s""" + VISIBLE)
	Optional<WantedAnswer> findForEmail(Long id);

	@Query("select a from WantedAnswer a left join fetch a.item where a.wanted.id = :wantedId and a.user.id = :userId")
	Optional<WantedAnswer> findByWantedAndUser(Long wantedId, Long userId);
}
