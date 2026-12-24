package io.github.gallileee.lendloop.item;

import java.util.List;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;

interface ItemPhotoRepository extends Repository<ItemPhoto, Long> {

	// Who may see a photo is who sees the item somewhere in the app: its owner, and while it is
	// lendable, the people who share a group with the owner. The version must be the current one.
	String VISIBLE = """
			from ItemPhoto p, Item i
			where i.id = p.itemId and i.id = :itemId and i.photoVersion = :version
			and (i.owner.id = :viewerId or (i.available = true and exists (
				select 1 from GroupMember mine, GroupMember theirs
				where mine.group.id = theirs.group.id
				and mine.user.id = :viewerId and theirs.user.id = i.owner.id)))""";

	// Lists of at most one: a bare byte[] result would be ambiguous (one value or an array of them).
	@Query("select p.picture " + VISIBLE)
	List<byte[]> findPicture(Long itemId, String version, Long viewerId);

	@Query("select p.thumbnail " + VISIBLE)
	List<byte[]> findThumbnail(Long itemId, String version, Long viewerId);

	ItemPhoto save(ItemPhoto photo);

	// A query rather than deleteById, which would load the pictures first.
	@Modifying(flushAutomatically = true)
	@Query("delete from ItemPhoto p where p.itemId = :itemId")
	void deleteByItemId(Long itemId);
}
