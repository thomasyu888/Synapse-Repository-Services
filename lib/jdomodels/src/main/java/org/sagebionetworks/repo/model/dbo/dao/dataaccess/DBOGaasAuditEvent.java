package org.sagebionetworks.repo.model.dbo.dao.dataaccess;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;

import org.sagebionetworks.repo.model.dbo.FieldColumn;
import org.sagebionetworks.repo.model.dbo.MigratableDatabaseObject;
import org.sagebionetworks.repo.model.dbo.TableMapping;
import org.sagebionetworks.repo.model.dbo.migration.BasicMigratableTableTranslation;
import org.sagebionetworks.repo.model.dbo.migration.MigratableTableTranslation;
import org.sagebionetworks.repo.model.migration.MigrationType;
import org.sagebionetworks.repo.model.query.jdo.SqlConstants;

/**
 * An immutable audit record of a Governance-as-a-Service action.
 */
public class DBOGaasAuditEvent implements MigratableDatabaseObject<DBOGaasAuditEvent, DBOGaasAuditEvent> {

	private static final FieldColumn[] FIELDS = new FieldColumn[] {
			new FieldColumn("id", SqlConstants.COL_GAAS_AUDIT_EVENT_ID, true).withIsBackupId(true),
			new FieldColumn("requestId", SqlConstants.COL_GAAS_AUDIT_EVENT_REQUEST_ID),
			new FieldColumn("eventType", SqlConstants.COL_GAAS_AUDIT_EVENT_EVENT_TYPE),
			new FieldColumn("actorId", SqlConstants.COL_GAAS_AUDIT_EVENT_ACTOR_ID),
			new FieldColumn("createdOn", SqlConstants.COL_GAAS_AUDIT_EVENT_CREATED_ON),
			new FieldColumn("details", SqlConstants.COL_GAAS_AUDIT_EVENT_DETAILS)
	};

	private static final TableMapping<DBOGaasAuditEvent> TABLE_MAPPING = new TableMapping<DBOGaasAuditEvent>() {

		@Override
		public DBOGaasAuditEvent mapRow(ResultSet rs, int rowNum) throws SQLException {
			DBOGaasAuditEvent dbo = new DBOGaasAuditEvent();
			dbo.setId(rs.getLong(SqlConstants.COL_GAAS_AUDIT_EVENT_ID));
			long requestId = rs.getLong(SqlConstants.COL_GAAS_AUDIT_EVENT_REQUEST_ID);
			dbo.setRequestId(rs.wasNull() ? null : requestId);
			dbo.setEventType(rs.getString(SqlConstants.COL_GAAS_AUDIT_EVENT_EVENT_TYPE));
			dbo.setActorId(rs.getLong(SqlConstants.COL_GAAS_AUDIT_EVENT_ACTOR_ID));
			dbo.setCreatedOn(rs.getLong(SqlConstants.COL_GAAS_AUDIT_EVENT_CREATED_ON));
			dbo.setDetails(rs.getString(SqlConstants.COL_GAAS_AUDIT_EVENT_DETAILS));
			return dbo;
		}

		@Override
		public String getTableName() {
			return SqlConstants.TABLE_GAAS_AUDIT_EVENT;
		}

		@Override
		public String getDDLFileName() {
			return SqlConstants.DDL_GAAS_AUDIT_EVENT;
		}

		@Override
		public FieldColumn[] getFieldColumns() {
			return FIELDS;
		}

		@Override
		public Class<? extends DBOGaasAuditEvent> getDBOClass() {
			return DBOGaasAuditEvent.class;
		}
	};

	private static final MigratableTableTranslation<DBOGaasAuditEvent, DBOGaasAuditEvent> MIGRATION_TRANSLATOR = new BasicMigratableTableTranslation<>();

	private Long id;
	private Long requestId;
	private String eventType;
	private Long actorId;
	private Long createdOn;
	private String details;

	public Long getId() {
		return id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public Long getRequestId() {
		return requestId;
	}

	public void setRequestId(Long requestId) {
		this.requestId = requestId;
	}

	public String getEventType() {
		return eventType;
	}

	public void setEventType(String eventType) {
		this.eventType = eventType;
	}

	public Long getActorId() {
		return actorId;
	}

	public void setActorId(Long actorId) {
		this.actorId = actorId;
	}

	public Long getCreatedOn() {
		return createdOn;
	}

	public void setCreatedOn(Long createdOn) {
		this.createdOn = createdOn;
	}

	public String getDetails() {
		return details;
	}

	public void setDetails(String details) {
		this.details = details;
	}

	@Override
	public TableMapping<DBOGaasAuditEvent> getTableMapping() {
		return TABLE_MAPPING;
	}

	@Override
	public MigrationType getMigratableTableType() {
		return MigrationType.GAAS_AUDIT_EVENT;
	}

	@Override
	public MigratableTableTranslation<DBOGaasAuditEvent, DBOGaasAuditEvent> getTranslator() {
		return MIGRATION_TRANSLATOR;
	}

	@Override
	public Class<? extends DBOGaasAuditEvent> getBackupClass() {
		return DBOGaasAuditEvent.class;
	}

	@Override
	public Class<? extends DBOGaasAuditEvent> getDatabaseObjectClass() {
		return DBOGaasAuditEvent.class;
	}

	@Override
	public List<MigratableDatabaseObject<?, ?>> getSecondaryTypes() {
		return null;
	}

	@Override
	public int hashCode() {
		return Objects.hash(id, requestId, eventType, actorId, createdOn, details);
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (obj == null || getClass() != obj.getClass()) {
			return false;
		}
		DBOGaasAuditEvent other = (DBOGaasAuditEvent) obj;
		return Objects.equals(id, other.id) && Objects.equals(requestId, other.requestId)
				&& Objects.equals(eventType, other.eventType) && Objects.equals(actorId, other.actorId)
				&& Objects.equals(createdOn, other.createdOn) && Objects.equals(details, other.details);
	}

	@Override
	public String toString() {
		return "DBOGaasAuditEvent [id=" + id + ", requestId=" + requestId + ", eventType=" + eventType + ", actorId="
				+ actorId + ", createdOn=" + createdOn + "]";
	}
}
