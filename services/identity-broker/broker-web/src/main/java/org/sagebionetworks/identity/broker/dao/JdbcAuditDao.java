package org.sagebionetworks.identity.broker.dao;

import java.time.Clock;
import java.util.List;

import org.sagebionetworks.identity.audit.AuditChain;
import org.sagebionetworks.identity.audit.AuditEntry;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The hash-chained AUDIT table (Audit-ddl.sql). Appends are serialized in this
 * process; the unique ID and PREV_HASH keys make a second broker writing the
 * same position fail and retry instead of forking the chain.
 */
public class JdbcAuditDao implements AuditDao {

	static final String COLUMNS = "ID, AT, EVENT, LOGIN_SUB, SYNAPSE_USER_ID, PROJECT_ID, ENTITY_ID, PERMISSION,"
			+ " OUTCOME, CODE, SESSION_ARN, SNAPSHOT_SHA256, PREV_HASH, HASH";

	static final RowMapper<AuditEntry> MAPPER = (rs, i) -> new AuditEntry(rs.getLong("ID"), rs.getString("AT"),
			rs.getString("EVENT"), rs.getString("LOGIN_SUB"), rs.getString("SYNAPSE_USER_ID"),
			rs.getString("PROJECT_ID"), rs.getString("ENTITY_ID"), rs.getString("PERMISSION"), rs.getString("OUTCOME"),
			rs.getString("CODE"), rs.getString("SESSION_ARN"), rs.getString("SNAPSHOT_SHA256"),
			rs.getString("PREV_HASH"), rs.getString("HASH"));

	static final int MAX_ATTEMPTS = 5;

	private final JdbcTemplate jdbc;
	private final TransactionTemplate tx;
	private final Clock clock;

	public JdbcAuditDao(JdbcTemplate jdbc, TransactionTemplate tx, Clock clock) {
		this.jdbc = jdbc;
		this.tx = tx;
		this.clock = clock;
	}

	@Override
	public synchronized AuditEntry append(AuditEntry draft) {
		DuplicateKeyException last = null;
		for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
			try {
				return tx.execute(status -> {
					List<AuditEntry> tail = jdbc.query("SELECT " + COLUMNS + " FROM `AUDIT` ORDER BY ID DESC LIMIT 1",
							MAPPER);
					AuditEntry sealed = AuditChain.seal(draft, tail.isEmpty() ? null : tail.get(0), clock.instant());
					jdbc.update("INSERT INTO `AUDIT` (" + COLUMNS + ") VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
							sealed.id(), sealed.at(), sealed.event(), sealed.loginSub(), sealed.synapseUserId(),
							sealed.projectId(), sealed.entityId(), sealed.permission(), sealed.outcome(), sealed.code(),
							sealed.sessionArn(), sealed.snapshotSha256(), sealed.prevHash(), sealed.hash());
					return sealed;
				});
			} catch (DuplicateKeyException e) {
				last = e; // another writer took this position: re-read the tail
			}
		}
		throw last;
	}

	@Override
	public List<AuditEntry> listAll() {
		return jdbc.query("SELECT " + COLUMNS + " FROM `AUDIT` ORDER BY ID", MAPPER);
	}
}
