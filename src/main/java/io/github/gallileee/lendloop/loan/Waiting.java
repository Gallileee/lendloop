package io.github.gallileee.lendloop.loan;

import io.github.gallileee.lendloop.item.Item;
import io.github.gallileee.lendloop.user.AppUser;
import io.github.gallileee.lendloop.user.EmailList;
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
import java.util.Collection;
import java.util.Objects;

// One person waiting for one item: for certain days, or, without them, for "as soon as it is free"
// (WaitingList). Never changed as an entity: turns are given and taken with update queries, which simply
// find nothing if the person has just gone.
@Entity
public class Waiting {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "item_id", nullable = false)
	private Item item;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private AppUser user;

	// When they started, which is their place in the line; for a request that someone else's got in the
	// way of, when they asked.
	@Column(nullable = false)
	private Instant since;

	@Column(name = "start_date")
	private LocalDate startDate;

	@Column(name = "due_date")
	private LocalDate dueDate;

	private String message;

	@Column(name = "from_request", nullable = false)
	private boolean fromRequest;

	@Column(name = "turn_until")
	private Instant turnUntil;

	@Column(name = "claimed_at")
	private Instant claimedAt;

	@Column(name = "told_at")
	private Instant toldAt;

	// The last email about a turn failed (V28).
	@Column(name = "untold_since")
	private Instant untoldSince;

	protected Waiting() {
		// for JPA
	}

	// days: null for as soon as it is free.
	public Waiting(Item item, AppUser user, Days days, Instant since) {
		this.item = item;
		this.user = user;
		this.startDate = days == null ? null : days.from();
		this.dueDate = days == null ? null : days.until();
		this.since = since;
	}

	// For a request that can't be met any more.
	public static Waiting insteadOf(Loan request) {
		Waiting waiting = new Waiting(request.getItem(), request.getBorrower(),
				request.isForDays() ? new Days(request.getStartDate(), request.getDueDate()) : null, request.getRequestedAt());
		waiting.message = request.getMessage();
		waiting.fromRequest = true;
		return waiting;
	}

	// A turn that was announced, for the demo.
	public Waiting withTurn(Instant until, Instant toldAt) {
		this.turnUntil = until;
		this.toldAt = toldAt;
		return this;
	}

	public boolean isForDays() {
		return startDate != null;
	}

	public boolean isPast(LocalDate today) {
		return dueDate != null && dueDate.isBefore(today);
	}

	// The days that have to be free for it: what is left of the wanted ones, or just today.
	Days needed(LocalDate today) {
		return startDate == null ? new Days(today, today)
				: new Days(startDate.isBefore(today) ? today : startDate, dueDate);
	}

	// The days that are theirs while it is their turn.
	Days wanted(LocalDate today) {
		return startDate == null ? Days.fromNow(today) : needed(today);
	}

	boolean isFree(Collection<Loan> taking, LocalDate today) {
		Days needed = needed(today);
		return taking.stream().noneMatch(l -> l.takes(needed.from(), needed.until(), today));
	}

	boolean wantsSameDaysAs(Waiting other) {
		return Objects.equals(startDate, other.startDate) && Objects.equals(dueDate, other.dueDate);
	}

	public boolean hasTurn(Instant now) {
		return turnUntil != null && turnUntil.isAfter(now);
	}

	// Whether nobody else can ask for these days before them. That always ends by itself: with the turn, and
	// without one at the latest when giving them a turn has failed (WaitingTurns).
	boolean isFirst(Instant now) {
		return untoldSince == null && (hasTurn(now) || (turnUntil == null && canBeTold()));
	}

	// An email to them has just failed; not worth another try yet.
	boolean isUnreachable(Instant retryAfter) {
		return untoldSince != null && claimedAt != null && claimedAt.isAfter(retryAfter);
	}

	// Without an email they wouldn't know that it is their turn, so they don't get one.
	boolean canBeTold() {
		return user.mayBeEmailed(EmailList.REQUESTS);
	}

	public Long getId() {
		return id;
	}

	public Item getItem() {
		return item;
	}

	public AppUser getUser() {
		return user;
	}

	public Instant getSince() {
		return since;
	}

	public LocalDate getStartDate() {
		return startDate;
	}

	public LocalDate getDueDate() {
		return dueDate;
	}

	public String getMessage() {
		return message;
	}

	public boolean isFromRequest() {
		return fromRequest;
	}

	public Instant getTurnUntil() {
		return turnUntil;
	}

	public Instant getToldAt() {
		return toldAt;
	}

	public Instant getUntoldSince() {
		return untoldSince;
	}
}
