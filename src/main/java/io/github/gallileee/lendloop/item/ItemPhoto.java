package io.github.gallileee.lendloop.item;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;

// The pictures of one item. Not mapped from Item, so loading items can't load them by accident;
// Item.photoVersion says whether there is one.
@Entity
class ItemPhoto {

	@Id
	@Column(name = "item_id")
	private Long itemId;

	@Column(nullable = false)
	private byte[] picture;

	@Column(nullable = false)
	private byte[] thumbnail;

	protected ItemPhoto() {
		// for JPA
	}

	ItemPhoto(Long itemId, ConvertedPhoto photo) {
		this.itemId = itemId;
		this.picture = photo.picture();
		this.thumbnail = photo.thumbnail();
	}
}
