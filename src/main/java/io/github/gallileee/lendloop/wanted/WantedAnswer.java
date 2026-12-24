package io.github.gallileee.lendloop.wanted;

import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.user.AppUser;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import java.time.Instant;

// "I have one": the item someone added for a WantedItem, or null once they deleted it (see V26).
@Entity
class WantedAnswer {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "wanted_id", nullable = false)
	private WantedItem wanted;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private AppUser user;

	@ManyToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "item_id")
	private Item item;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected WantedAnswer() {
		// for JPA
	}

	WantedAnswer(WantedItem wanted, AppUser user, Item item, Instant createdAt) {
		this.wanted = wanted;
		this.user = user;
		this.item = item;
		this.createdAt = createdAt;
	}

	Long getId() {
		return id;
	}

	WantedItem getWanted() {
		return wanted;
	}

	Item getItem() {
		return item;
	}

	// Something else, after the first one was deleted or taken off the shelf.
	void replaceItem(Item item) {
		this.item = item;
	}

	boolean canBeBorrowed() {
		return item != null && item.isAvailable();
	}
}
