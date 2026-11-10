package org.sagebionetworks.repo.model.dbo.dao.dataaccess;

import java.util.Date;
import java.util.List;

import org.sagebionetworks.ids.IdGenerator;
import org.sagebionetworks.ids.IdType;
import org.sagebionetworks.repo.model.dbo.DBOBasicDao;
import org.sagebionetworks.repo.model.gaas.GaasAuditEvent;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;
import org.sagebionetworks.repo.transactions.WriteTransaction;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class GaasAuditEventDaoImpl implements GaasAuditEventDao {

	private static final RowMapper<GaasAuditEvent> EVENT_MAPPER = (rs, rowNum) -> {
		long requestId = rs.getLong("REQUEST_ID");
		boolean noRequest = rs.wasNull();
		return new GaasAuditEvent()
				.setId(String.valueOf(rs.getLong("ID")))
				.setRequestId(noRequest ? null : String.valueOf(requestId))
				.setEventType(GaasAuditEventType.valueOf(rs.getString("EVENT_TYPE")))
				.setActorId(String.valueOf(rs.getLong("ACTOR_ID")))
				.setCreatedOn(new Date(rs.getLong("CREATED_ON")))
				.setDetails(rs.getString("DETAILS"));
	};

	private final IdGenerator idGenerator;
	private final JdbcTemplate jdbcTemplate;
	private final DBOBasicDao basicDao;

	public GaasAuditEventDaoImpl(IdGenerator idGenerator, JdbcTemplate jdbcTemplate, DBOBasicDao basicDao) {
		this.idGenerator = idGenerator;
		this.jdbcTemplate = jdbcTemplate;
		this.basicDao = basicDao;
	}

	@WriteTransaction
	@Override
	public GaasAuditEvent create(String requestId, GaasAuditEventType eventType, Long actorId, String details) {
		ValidateArgument.required(eventType, "eventType");
		ValidateArgument.required(actorId, "actorId");
		DBOGaasAuditEvent dbo = new DBOGaasAuditEvent();
		dbo.setId(idGenerator.generateNewId(IdType.GAAS_AUDIT_EVENT_ID));
		dbo.setRequestId(requestId == null ? null : Long.parseLong(requestId));
		dbo.setEventType(eventType.name());
		dbo.setActorId(actorId);
		dbo.setCreatedOn(System.currentTimeMillis());
		dbo.setDetails(details);
		basicDao.createNew(dbo);
		return new GaasAuditEvent()
				.setId(dbo.getId().toString())
				.setRequestId(requestId)
				.setEventType(eventType)
				.setActorId(actorId.toString())
				.setCreatedOn(new Date(dbo.getCreatedOn()))
				.setDetails(details);
	}

	@Override
	public List<GaasAuditEvent> listForRequest(String requestId, long limit, long offset) {
		ValidateArgument.required(requestId, "requestId");
		return jdbcTemplate.query("SELECT * FROM GAAS_AUDIT_EVENT WHERE REQUEST_ID = ? ORDER BY ID LIMIT ? OFFSET ?",
				EVENT_MAPPER, Long.parseLong(requestId), limit, offset);
	}

	@WriteTransaction
	@Override
	public void truncateAll() {
		jdbcTemplate.update("DELETE FROM GAAS_AUDIT_EVENT WHERE ID > -1");
	}
}
