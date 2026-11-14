package org.sagebionetworks.identity.broker.dao;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

/** {@link BindingDao} over the broker's own BINDING table (Binding-ddl.sql). */
public class JdbcBindingDao implements BindingDao {

	static final String SELECT = "SELECT LOGIN_SUB, SYNAPSE_USER_ID, SOURCE, SNAPSHOT_SHA256, CREATED_ON FROM `BINDING`";

	static final RowMapper<Binding> MAPPER = (rs, i) -> new Binding(rs.getString("LOGIN_SUB"),
			String.valueOf(rs.getLong("SYNAPSE_USER_ID")), rs.getString("SOURCE"), rs.getString("SNAPSHOT_SHA256"),
			rs.getTimestamp("CREATED_ON").toInstant());

	private final JdbcTemplate jdbc;

	public JdbcBindingDao(JdbcTemplate jdbc) {
		this.jdbc = jdbc;
	}

	@Override
	public Optional<Binding> findByLoginSub(String loginSub) {
		return first(jdbc.query(SELECT + " WHERE LOGIN_SUB = ?", MAPPER, loginSub));
	}

	@Override
	public Optional<Binding> findBySynapseUserId(String synapseUserId) {
		return first(jdbc.query(SELECT + " WHERE SYNAPSE_USER_ID = ?", MAPPER, Long.parseLong(synapseUserId)));
	}

	@Override
	public void create(Binding b) {
		jdbc.update("INSERT INTO `BINDING` (LOGIN_SUB, SYNAPSE_USER_ID, SOURCE, SNAPSHOT_SHA256, CREATED_ON)"
				+ " VALUES (?, ?, ?, ?, ?)", b.loginSub(), Long.parseLong(b.synapseUserId()), b.source(),
				b.snapshotSha256(), Timestamp.from(b.createdOn()));
	}

	private static <T> Optional<T> first(List<T> l) {
		return l.isEmpty() ? Optional.empty() : Optional.of(l.get(0));
	}
}
