package org.sagebionetworks.identity.broker.dao;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;

/** {@link MigrationWindowDao} over the broker's own MIGRATION_WINDOW table. */
public class JdbcMigrationWindowDao implements MigrationWindowDao {

	private final JdbcTemplate jdbc;

	public JdbcMigrationWindowDao(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<Instant> openedOn(String projectId) {
		List<Instant> l = jdbc.query("SELECT OPENED_ON FROM `MIGRATION_WINDOW` WHERE PROJECT_ID = ?",
				(rs, i) -> rs.getTimestamp(1).toInstant(), Long.parseLong(projectId));
		return l.isEmpty() ? Optional.empty() : Optional.of(l.get(0));
	}

	@Override
	public boolean open(String projectId, Instant at) {
		return jdbc.update("INSERT IGNORE INTO `MIGRATION_WINDOW` (PROJECT_ID, OPENED_ON) VALUES (?, ?)",
				Long.parseLong(projectId), Timestamp.from(at)) > 0;
	}

	@Override
	public boolean close(String projectId) {
		return jdbc.update("DELETE FROM `MIGRATION_WINDOW` WHERE PROJECT_ID = ?", Long.parseLong(projectId)) > 0;
	}
}
