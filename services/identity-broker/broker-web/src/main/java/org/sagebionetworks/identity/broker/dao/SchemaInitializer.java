package org.sagebionetworks.identity.broker.dao;

import java.io.IOException;
import java.io.InputStream;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.nio.charset.StandardCharsets;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Creates the broker's tables when missing, from the DDL files in
 * {@code schema/}, as Synapse's DDLUtils does with its {@code *-ddl.sql}
 * files. Waits for the database to accept connections first. {@code Audit-events.sql} then gives an existing
 * {@code AUDIT} table every event of {@link org.sagebionetworks.identity.audit.AuditEvent} (appending to an ENUM
 * changes only the table's metadata).
 */
public class SchemaInitializer {

	private static final Logger LOG = System.getLogger(SchemaInitializer.class.getName());

	public static final List<String> DDL_FILES = List.of("schema/Binding-ddl.sql", "schema/Audit-ddl.sql",
			"schema/Audit-events.sql", "schema/MigrationWindow-ddl.sql");

	private final JdbcTemplate jdbc;
	private final int maxAttempts;
	private final long retryMillis;

	public SchemaInitializer(JdbcTemplate jdbc, int maxAttempts, long retryMillis) {
		this.jdbc = jdbc;
		this.maxAttempts = maxAttempts;
		this.retryMillis = retryMillis;
	}

	public void createTablesIfMissing() {
		RuntimeException last = null;
		for (int attempt = 1; attempt <= maxAttempts; attempt++) {
			try {
				for (String file : DDL_FILES) {
					jdbc.execute(load(file));
				}
				LOG.log(Level.INFO, "Broker tables ready");
				return;
			} catch (org.springframework.dao.DataAccessException e) {
				last = e;
				LOG.log(Level.INFO, "Database not ready (attempt {0}/{1}): {2}", attempt, maxAttempts, e.getMessage());
				try {
					Thread.sleep(retryMillis);
				} catch (InterruptedException ie) {
					Thread.currentThread().interrupt();
					break;
				}
			}
		}
		throw new IllegalStateException("Could not create the broker tables", last);
	}

	static String load(String resource) {
		try (InputStream in = SchemaInitializer.class.getClassLoader().getResourceAsStream(resource)) {
			if (in == null) {
				throw new IllegalStateException("Missing " + resource);
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}
}
