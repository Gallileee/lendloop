package io.github.gallileee.lendloop.loan;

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

// One person waiting to hear that a lent-out item is back (ReturnWatches).
@Entity
public class ReturnWatch {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "item_id", nullable = false)
	private Item item;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private AppUser user;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected ReturnWatch() {
		// for JPA
	}

	public ReturnWatch(Item item, AppUser user, Instant createdAt) {
		this.item = item;
		this.user = user;
		this.createdAt = createdAt;
	}

	public Item getItem() {
		return item;
	}

	public AppUser getUser() {
		return user;
	}
}
