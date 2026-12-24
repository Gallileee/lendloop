package io.github.gallileee.lendloop.wanted;

import io.github.gallileee.lendloop.group.AppGroup;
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
import java.time.LocalDate;

// A thing someone asks one of their groups for (WantedItems).
@Entity
public class WantedItem {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "group_id", nullable = false)
	private AppGroup group;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "asker_id", nullable = false)
	private AppUser asker;

	@Column(nullable = false, length = 100)
	private String title;

	@Column(length = 300)
	private String note;

	// The last day the group sees it.
	@Column(name = "needed_until", nullable = false)
	private LocalDate neededUntil;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	protected WantedItem() {
		// for JPA
	}

	public WantedItem(AppGroup group, AppUser asker, String title, String note, LocalDate neededUntil,
			Instant createdAt) {
		this.group = group;
		this.asker = asker;
		this.title = title;
		this.note = note;
		this.neededUntil = neededUntil;
		this.createdAt = createdAt;
	}

	public Long getId() {
		return id;
	}

	public AppGroup getGroup() {
		return group;
	}

	public AppUser getAsker() {
		return asker;
	}

	public String getTitle() {
		return title;
	}

	public String getNote() {
		return note;
	}

	public LocalDate getNeededUntil() {
		return neededUntil;
	}
}
