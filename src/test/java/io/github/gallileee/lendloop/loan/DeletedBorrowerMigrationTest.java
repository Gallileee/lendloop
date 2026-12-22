package io.github.gallileee.lendloop.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

// V21 on a database that already has loans of every kind: they stay as they were, and the new rule
// for deleted borrowers holds. PostgresMigrationTest runs the same check on PostgreSQL.
public class DeletedBorrowerMigrationTest {

	private static final String URL = "jdbc:h2:mem:v21;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1";

	@Test
	void existingLoansStayAsTheyWere() {
		// One connection that stays open: H2 evaluates a check constraint with the connection that
		// created it, and fails once that one is closed.
		var db = new SingleConnectionDataSource(URL, "sa", "", true);
		check(db, "public");
		db.destroy();
	}

	// Migrates an empty schema to V20, adds loans, then migrates to V21. The data source must
	// already use that schema.
	public static void check(DataSource db, String schema) {
		JdbcTemplate sql = new JdbcTemplate(db);
		flywayUpTo("20", db, schema).migrate();
		sql.update("insert into app_user (id, email, display_name, password_hash, created_at) values"
				+ " (1, 'alex@example.com', 'Alex', 'x', current_timestamp),"
				+ " (2, 'sam@example.com', 'Sam', 'x', current_timestamp)");
		sql.update("insert into item (id, owner_id, name, category, available, created_at, search_text, search_stems)"
				+ " values (1, 1, 'Catan', 'GAME', true, current_timestamp, 'catan', ' catan ')");
		String columns = "insert into loan (item_id, borrower_id, borrower_name, status, message, due_date, requested_at)";
		for (String status : new String[] { "REQUESTED", "ACTIVE", "RETURNED", "DECLINED", "CANCELLED", "LAPSED" }) {
			sql.update(columns + " values (1, 2, null, ?, 'please', current_date, current_timestamp)", status);
		}
		sql.update(columns + " values (1, null, 'Granny', 'RETURNED', null, current_date, current_timestamp)");
		String all = "select id, item_id, borrower_id, borrower_name, status, message, due_date, requested_at from loan order by id";
		var before = sql.queryForList(all);

		flywayUpTo("21", db, schema).migrate();

		assertThat(sql.queryForList(all)).hasSize(7).isEqualTo(before);
		assertThat(sql.queryForObject("select count(*) from loan where borrower_deleted", Integer.class)).isZero();
		// A deleted borrower: only a returned loan, and with nothing left about them.
		String forget = "update loan set borrower_deleted = true, borrower_id = null, message = null where status = ?";
		assertThat(sql.update(forget + " and borrower_name is null", "RETURNED")).isOne();
		assertThatThrownBy(() -> sql.update(forget, "ACTIVE")).hasMessageContaining("ck_loan_one_borrower");
		for (String identifying : new String[] { "message = 'hi'", "borrower_id = 2", "borrower_name = 'Sam'" }) {
			assertThatThrownBy(() -> sql.update("update loan set " + identifying + " where borrower_deleted"))
				.as(identifying)
				.hasMessageContaining("ck_loan_one_borrower");
		}
		// Still refused: nobody at all, without saying that the account was deleted.
		assertThatThrownBy(() -> sql.update("update loan set borrower_name = null where borrower_name = 'Granny'"))
			.hasMessageContaining("ck_loan_one_borrower");
	}

	private static Flyway flywayUpTo(String version, DataSource db, String schema) {
		return Flyway.configure().dataSource(db).defaultSchema(schema).target(version).load();
	}
}
