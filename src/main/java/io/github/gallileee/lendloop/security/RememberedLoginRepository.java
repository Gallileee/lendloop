package io.github.gallileee.lendloop.security;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

interface RememberedLoginRepository extends JpaRepository<RememberedLogin, Long> {

	@Query("select r from RememberedLogin r join fetch r.user where r.tokenHash = :tokenHash")
	Optional<RememberedLogin> findByTokenHash(String tokenHash);

	@Modifying
	@Query("delete from RememberedLogin r where r.tokenHash = :tokenHash")
	int deleteByTokenHash(String tokenHash);

	@Modifying
	@Query("delete from RememberedLogin r where r.expiresAt <= :now")
	int deleteExpired(Instant now);
}
