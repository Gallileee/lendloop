package io.github.gallileee.lendloop.security;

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

// A browser that stays logged in. Holds the hash of the key in its cookie, never the key itself.
@Entity
class RememberedLogin {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "user_id", nullable = false)
	private AppUser user;

	@Column(name = "token_hash", nullable = false)
	private String tokenHash;

	@Column(name = "session_version", nullable = false)
	private int sessionVersion;

	@Column(name = "expires_at", nullable = false)
	private Instant expiresAt;

	protected RememberedLogin() {
		// for JPA
	}

	RememberedLogin(AppUser user, String tokenHash, int sessionVersion, Instant expiresAt) {
		this.user = user;
		this.tokenHash = tokenHash;
		this.sessionVersion = sessionVersion;
		this.expiresAt = expiresAt;
	}

	AppUser getUser() {
		return user;
	}

	String getTokenHash() {
		return tokenHash;
	}

	Instant getExpiresAt() {
		return expiresAt;
	}

	// Not expired, and the account hasn't ended its sessions since.
	boolean isValidAt(Instant now) {
		return now.isBefore(expiresAt) && sessionVersion == user.getSessionVersion();
	}
}
