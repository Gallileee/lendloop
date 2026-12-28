package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

// The connection that ran the migrations doesn't live as long as the app: the pool retires it after
// 30 minutes. On H2 a check like "status in ('A', 'B')" keeps that connection and fails once it is
// closed, so no loan could be saved any more (fixed by V22). Here it is closed right away.
class ClosedMigrationConnectionTest {

	private static final String URL = "jdbc:h2:mem:closed-migration;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

	@Test
	void loansAndItemsCanStillBeSaved() {
		var migrating = new SingleConnectionDataSource(URL, "sa", "", true);
		Flyway.configure().dataSource(migrating).load().migrate();
		migrating.destroy();

		JdbcTemplate sql = new JdbcTemplate(new DriverManagerDataSource(URL, "sa", ""));
		sql.update("insert into app_user (id, email, display_name, password_hash, created_at) values"
				+ " (1, 'alex@example.com', 'Alex', 'x', current_timestamp),"
				+ " (2, 'sam@example.com', 'Sam', 'x', current_timestamp)");
		sql.update("insert into item (id, owner_id, name, category, available, created_at, search_text, search_stems, isbn)"
				+ " values (1, 1, 'Dune', 'BOOK', true, current_timestamp, 'dune', ' dune ', '9780441013593')");
		String loan = "insert into loan (item_id, borrower_id, borrower_name, status, due_date, start_date, reserved_at, requested_at)"
				+ " values (1, ?, ?, ?, current_date, current_date, current_timestamp, current_timestamp)";
		for (LoanStatus status : LoanStatus.values()) {
			assertThat(sql.update(loan, 2, null, status.name())).as(status.name()).isOne();
		}
		assertThat(sql.update(loan, null, "Granny", "ACTIVE")).isOne();

		// The rules themselves still hold.
		assertThatThrownBy(() -> sql.update(loan, 2, null, "LOST")).hasMessageContaining("ck_loan_status");
		assertThatThrownBy(() -> sql.update(loan, null, "Granny", "REQUESTED"))
			.hasMessageContaining("ck_loan_outside_never_requested");
		assertThatThrownBy(() -> sql.update(loan, null, null, "RETURNED")).hasMessageContaining("ck_loan_one_borrower");
		sql.execute("shutdown");
	}
}
