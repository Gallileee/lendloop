package io.github.gallileee.lendloop.user;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import io.github.gallileee.lendloop.web.LanguageResolver;
import java.time.Instant;
import java.util.Locale;

@Entity
@Table(name = "app_user")
public class AppUser {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, unique = true)
	private String email;

	@Column(name = "display_name", nullable = false)
	private String displayName;

	@Column(name = "password_hash", nullable = false)
	private String passwordHash;

	@Column(name = "created_at", nullable = false)
	private Instant createdAt;

	// Emails about things I borrowed: due tomorrow, overdue.
	@Column(name = "remind_borrowed", nullable = false)
	private boolean remindBorrowed = true;

	// An email when something I lent out becomes overdue.
	@Column(name = "notify_lent_overdue", nullable = false)
	private boolean notifyLentOverdue = true;

	// See V17__request_emails.sql: an email about a new borrow request for my things, and about
	// the answer to my own requests.
	@Column(name = "notify_requests", nullable = false)
	private boolean notifyRequests = true;

	// See V20__request_digest.sql: new requests for my things in one email a day
	// (RequestDigestJob) instead of one each.
	@Column(name = "request_digest", nullable = false)
	private boolean requestDigest;

	// See V9__session_version.sql: sessions that logged in with an older number are ended.
	@Column(name = "session_version", nullable = false)
	private int sessionVersion;

	// See V10__email_verification.sql. Null until the user follows a link sent to the address.
	@Column(name = "email_verified_at")
	private Instant emailVerifiedAt;

	// See V11__preferred_language.sql: the language of this user's emails, "en" or "cs".
	@Column(name = "preferred_language", nullable = false, length = 8)
	private String preferredLanguage = LanguageResolver.ENGLISH.getLanguage();

	// See V13__book_covers.sql: off until the user turns it on, since covers load from Open Library.
	@Column(name = "show_book_covers", nullable = false)
	private boolean showBookCovers;

	// See V15__unconfirmed_account_cleanup.sql: when we warned that this unconfirmed, unused
	// account will be deleted. Null if not warned.
	@Column(name = "deletion_warned_at")
	private Instant deletionWarnedAt;

	// See V23__calendar_link.sql. Read-only here, because saving other settings at the same moment
	// would bring a replaced link back; written with AppUserRepository.setCalendarToken.
	@Column(name = "calendar_token", length = 43, insertable = false, updatable = false)
	private String calendarToken;

	protected AppUser() {
		// for JPA
	}

	public AppUser(String email, String displayName, String passwordHash) {
		this.email = email;
		this.displayName = displayName;
		this.passwordHash = passwordHash;
		this.createdAt = Instant.now();
	}

	// Only a supported language is stored; anything else keeps the current one.
	public void changeLanguage(Locale locale) {
		Locale supported = locale == null ? null : LanguageResolver.supported(locale.getLanguage());
		if (supported != null) {
			this.preferredLanguage = supported.getLanguage();
		}
	}

	// The language to write this user's emails in.
	public Locale getLocale() {
		Locale supported = LanguageResolver.supported(preferredLanguage);
		return supported != null ? supported : LanguageResolver.ENGLISH;
	}

	public void changeBookCovers(boolean show) {
		this.showBookCovers = show;
	}

	public boolean isShowBookCovers() {
		return showBookCovers;
	}

	public void changeSettings(String displayName, boolean remindBorrowed, boolean notifyLentOverdue) {
		this.displayName = displayName;
		this.remindBorrowed = remindBorrowed;
		this.notifyLentOverdue = notifyLentOverdue;
	}

	public void changeNotifyRequests(boolean notifyRequests) {
		this.notifyRequests = notifyRequests;
	}

	public void changeRequestDigest(boolean requestDigest) {
		this.requestDigest = requestDigest;
	}

	// After a password change or reset; the caller has already hashed it. Every session that is
	// logged in now is ended, because one of them may belong to whoever knew the old password.
	public void changePasswordHash(String passwordHash) {
		this.passwordHash = passwordHash;
		endAllSessions();
	}

	// "Log out everywhere". The caller logs the current session in again if it should stay.
	public void endAllSessions() {
		sessionVersion++;
	}

	// The user followed a link we emailed them (sign-up confirmation or password reset), so the
	// address is theirs. The first time counts; later calls change nothing.
	public void markEmailVerified(Instant when) {
		if (emailVerifiedAt == null) {
			emailVerifiedAt = when;
		}
	}

	// The user opened the link sent to the new address, so it is confirmed from now on. Every
	// session is ended: the login name changed, and a session someone else holds shouldn't
	// outlive a change of the address that password resets go to.
	public void changeEmail(String newEmail, Instant confirmedAt) {
		this.email = newEmail;
		this.emailVerifiedAt = confirmedAt;
		endAllSessions();
	}

	public boolean isEmailVerified() {
		return emailVerifiedAt != null;
	}

	// The "confirm or it will be deleted" email went out.
	public void markDeletionWarned(Instant when) {
		this.deletionWarnedAt = when;
	}

	public Instant getDeletionWarnedAt() {
		return deletionWarnedAt;
	}

	public Instant getEmailVerifiedAt() {
		return emailVerifiedAt;
	}

	// Whether a notification of this kind may be emailed: the user wants it, and the address is
	// confirmed, so a typo at sign-up doesn't send a stranger reminders.
	public boolean mayBeEmailed(EmailList list) {
		return isEmailVerified() && wants(list);
	}

	public int getSessionVersion() {
		return sessionVersion;
	}

	// From an unsubscribe link: turns one kind of email off and leaves the other as it is.
	public void turnOff(EmailList list) {
		switch (list) {
			case BORROWED -> remindBorrowed = false;
			case LENT -> notifyLentOverdue = false;
			case REQUESTS -> notifyRequests = false;
		}
	}

	public boolean wants(EmailList list) {
		return switch (list) {
			case BORROWED -> remindBorrowed;
			case LENT -> notifyLentOverdue;
			case REQUESTS -> notifyRequests;
		};
	}

	public Long getId() {
		return id;
	}

	public String getEmail() {
		return email;
	}

	public String getDisplayName() {
		return displayName;
	}

	public String getPasswordHash() {
		return passwordHash;
	}

	public Instant getCreatedAt() {
		return createdAt;
	}

	public boolean isRemindBorrowed() {
		return remindBorrowed;
	}

	public boolean isNotifyLentOverdue() {
		return notifyLentOverdue;
	}

	public boolean isNotifyRequests() {
		return notifyRequests;
	}

	public boolean isRequestDigest() {
		return requestDigest;
	}
}
