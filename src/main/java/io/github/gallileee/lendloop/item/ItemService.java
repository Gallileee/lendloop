package io.github.gallileee.lendloop.item;

import io.github.gallileee.lendloop.book.Isbn;
import io.github.gallileee.lendloop.user.AppUserRepository;
import io.github.gallileee.lendloop.web.Dates;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// Every method takes the owner's id and only ever touches that owner's items.
@Service
public class ItemService {

	static final int PAGE_SIZE = 20;

	// In name order (ignoring case); the id keeps equal names in the same order on every page.
	private static final Sort NAME_ORDER = Sort.by(Sort.Order.asc("name").ignoreCase(), Sort.Order.asc("id"));

	private final ItemRepository items;
	private final AppUserRepository users;
	private final ItemPhotoRepository photos;
	private final Dates dates;
	private final List<ItemGoneListener> goneListeners;

	public ItemService(ItemRepository items, AppUserRepository users, ItemPhotoRepository photos, Dates dates,
			List<ItemGoneListener> goneListeners) {
		this.items = items;
		this.users = users;
		this.photos = photos;
		this.dates = dates;
		this.goneListeners = goneListeners;
	}

	// One page of My things; pages count from 1, also when nothing matches. `total` counts all the
	// owner's items, so the page can tell "nothing matches" from "nothing here yet".
	public record MyThings(List<Item> items, MyThingsFilter filter, long matching, long total, int page, int pages) {
	}

	// A page outside the range shows the nearest one.
	@Transactional(readOnly = true)
	public MyThings search(Long ownerId, MyThingsFilter filter, int page) {
		Specification<Item> wanted = MyThingsSpecs.ownedBy(ownerId).and(MyThingsSpecs.matching(filter, dates.today()));
		long total = items.countByOwnerId(ownerId);
		long matching = filter.isActive() ? items.count(wanted) : total;
		int pages = (int) Math.max(1, (matching + PAGE_SIZE - 1) / PAGE_SIZE);
		int shown = Math.min(Math.max(1, page), pages);
		List<Item> found = items.findBy(wanted,
				query -> query.sortBy(NAME_ORDER).slice(PageRequest.of(shown - 1, PAGE_SIZE, NAME_ORDER)).getContent());
		return new MyThings(found, filter, matching, total, shown, pages);
	}

	@Transactional(readOnly = true)
	public List<Item> listOwnedBy(Long ownerId) {
		return items.findByOwnerIdOrderByNameAsc(ownerId);
	}

	@Transactional(readOnly = true)
	public Item getOwned(Long id, Long ownerId) {
		return items.findByIdAndOwnerId(id, ownerId).orElseThrow(() -> new ItemNotFoundException(id));
	}

	@Transactional
	public Item create(Long ownerId, ItemForm form) {
		return create(ownerId, form, null);
	}

	// photo: null for none.
	@Transactional
	public Item create(Long ownerId, ItemForm form, ConvertedPhoto photo) {
		Item item = new Item(users.getReferenceById(ownerId), form.getName().trim(), blankToNull(form.getDescription()),
				form.getCategory(), form.isAvailable());
		item.setIsbn(Isbn.parse(form.getIsbn()).orElse(null));
		items.save(item);
		if (photo != null) {
			setPhoto(item, photo);
		}
		return item;
	}

	@Transactional
	public Item update(Long id, Long ownerId, ItemForm form) {
		return update(id, ownerId, form, null);
	}

	// photo: null keeps the one it has, unless the form says to remove it.
	@Transactional
	public Item update(Long id, Long ownerId, ItemForm form, ConvertedPhoto photo) {
		boolean wasLent = getOwned(id, ownerId).isAvailable();
		if (wasLent && !form.isAvailable()) {
			// It ends its open requests, so everything is locked as for deleting it.
			lock(id, ownerId);
		}
		Item item = getOwned(id, ownerId);
		item.update(form.getName().trim(), blankToNull(form.getDescription()), form.getCategory(), form.isAvailable());
		item.setIsbn(Isbn.parse(form.getIsbn()).orElse(null));
		if (photo != null) {
			setPhoto(item, photo);
		}
		else if (form.isRemovePhoto() && item.getPhotoVersion() != null) {
			item.setPhotoVersion(null);
			photos.deleteByItemId(id);
		}
		if (wasLent && !item.isAvailable()) {
			items.flush();
			goneListeners.forEach(l -> l.itemGone(item, false));
		}
		return item;
	}

	// For the demo's own pictures (DemoData): the same conversion as an upload.
	@Transactional
	public void addPhoto(Item item, ConvertedPhoto photo) {
		setPhoto(items.save(item), photo);
	}

	// The item's row is written first (the delete query flushes it) and stays locked until the commit,
	// so two uploads for one item at the same moment follow each other.
	private void setPhoto(Item item, ConvertedPhoto photo) {
		item.setPhotoVersion(UUID.randomUUID().toString().replace("-", ""));
		photos.deleteByItemId(item.getId());
		photos.save(new ItemPhoto(item.getId(), photo));
	}

	// Deleting would also delete its loans (on delete cascade), so a lent-out item has to be
	// marked as returned first. Open requests for it go too, and so does its photo; whoever asked or
	// waited for it is told (WaitingList.itemGone).
	@Transactional
	public void delete(Long id, Long ownerId) {
		Item item = getOwned(id, ownerId);
		// Its open loans too, because deleting the item deletes them.
		lock(id, ownerId);
		if (items.isLentOut(id)) {
			throw new ItemLentOutException();
		}
		// Someone counts on it: they have to be told first.
		if (items.isReserved(id, dates.today())) {
			throw new ItemReservedException();
		}
		goneListeners.forEach(l -> l.itemGone(item, true));
		items.delete(item);
	}

	// Locked, so it can't be asked for, lent or promised at the same moment, in the order in which LoanService
	// does it: the owner, the open loans, the item.
	private void lock(Long id, Long ownerId) {
		users.findAndLock(ownerId);
		items.lockOpenLoans(id);
		items.findAndLock(id);
	}

	public static class ItemLentOutException extends RuntimeException {

		ItemLentOutException() {
			super("A lent-out item can't be deleted");
		}
	}

	public static class ItemReservedException extends RuntimeException {

		ItemReservedException() {
			super("A reserved item can't be deleted");
		}
	}

	private static String blankToNull(String text) {
		return text == null || text.isBlank() ? null : text.trim();
	}
}
