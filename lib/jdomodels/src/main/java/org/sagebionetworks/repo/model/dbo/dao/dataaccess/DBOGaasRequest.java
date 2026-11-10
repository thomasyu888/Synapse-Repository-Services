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
 * A Governance-as-a-Service unified data access request. The request itself is kept as JSON; the
 * access requirements it covers are in the secondary {@link DBOGaasRequestAccessRequirement} table
 * so they can be queried.
 */
public class DBOGaasRequest implements MigratableDatabaseObject<DBOGaasRequest, DBOGaasRequest> {

	private static final FieldColumn[] FIELDS = new FieldColumn[] {
			new FieldColumn("id", SqlConstants.COL_GAAS_REQUEST_ID, true).withIsBackupId(true),
			new FieldColumn("etag", SqlConstants.COL_GAAS_REQUEST_ETAG).withIsEtag(true),
			new FieldColumn("createdBy", SqlConstants.COL_GAAS_REQUEST_CREATED_BY),
			new FieldColumn("createdOn", SqlConstants.COL_GAAS_REQUEST_CREATED_ON),
			new FieldColumn("modifiedOn", SqlConstants.COL_GAAS_REQUEST_MODIFIED_ON),
			new FieldColumn("state", SqlConstants.COL_GAAS_REQUEST_STATE),
			new FieldColumn("requestJson", SqlConstants.COL_GAAS_REQUEST_REQUEST_JSON)
	};

	private static final TableMapping<DBOGaasRequest> TABLE_MAPPING = new TableMapping<DBOGaasRequest>() {

		@Override
		public DBOGaasRequest mapRow(ResultSet rs, int rowNum) throws SQLException {
			DBOGaasRequest dbo = new DBOGaasRequest();
			dbo.setId(rs.getLong(SqlConstants.COL_GAAS_REQUEST_ID));
			dbo.setEtag(rs.getString(SqlConstants.COL_GAAS_REQUEST_ETAG));
			dbo.setCreatedBy(rs.getLong(SqlConstants.COL_GAAS_REQUEST_CREATED_BY));
			dbo.setCreatedOn(rs.getLong(SqlConstants.COL_GAAS_REQUEST_CREATED_ON));
			dbo.setModifiedOn(rs.getLong(SqlConstants.COL_GAAS_REQUEST_MODIFIED_ON));
			dbo.setState(rs.getString(SqlConstants.COL_GAAS_REQUEST_STATE));
			dbo.setRequestJson(rs.getString(SqlConstants.COL_GAAS_REQUEST_REQUEST_JSON));
			return dbo;
		}

		@Override
		public String getTableName() {
			return SqlConstants.TABLE_GAAS_REQUEST;
		}

		@Override
		public String getDDLFileName() {
			return SqlConstants.DDL_GAAS_REQUEST;
		}

		@Override
		public FieldColumn[] getFieldColumns() {
			return FIELDS;
		}

		@Override
		public Class<? extends DBOGaasRequest> getDBOClass() {
			return DBOGaasRequest.class;
		}
	};

	private static final MigratableTableTranslation<DBOGaasRequest, DBOGaasRequest> MIGRATION_TRANSLATOR = new BasicMigratableTableTranslation<>();

	private Long id;
	private String etag;
	private Long createdBy;
	private Long createdOn;
	private Long modifiedOn;
	private String state;
	private String requestJson;

	public Long getId() {
		return id;
	}

	public void setId(Long id) {
		this.id = id;
	}

	public String getEtag() {
		return etag;
	}

	public void setEtag(String etag) {
		this.etag = etag;
	}

	public Long getCreatedBy() {
		return createdBy;
	}

	public void setCreatedBy(Long createdBy) {
		this.createdBy = createdBy;
	}

	public Long getCreatedOn() {
		return createdOn;
	}

	public void setCreatedOn(Long createdOn) {
		this.createdOn = createdOn;
	}

	public Long getModifiedOn() {
		return modifiedOn;
	}

	public void setModifiedOn(Long modifiedOn) {
		this.modifiedOn = modifiedOn;
	}

	public String getState() {
		return state;
	}

	public void setState(String state) {
		this.state = state;
	}

	public String getRequestJson() {
		return requestJson;
	}

	public void setRequestJson(String requestJson) {
		this.requestJson = requestJson;
	}

	@Override
	public TableMapping<DBOGaasRequest> getTableMapping() {
		return TABLE_MAPPING;
	}

	@Override
	public MigrationType getMigratableTableType() {
		return MigrationType.GAAS_REQUEST;
	}

	@Override
	public MigratableTableTranslation<DBOGaasRequest, DBOGaasRequest> getTranslator() {
		return MIGRATION_TRANSLATOR;
	}

	@Override
	public Class<? extends DBOGaasRequest> getBackupClass() {
		return DBOGaasRequest.class;
	}

	@Override
	public Class<? extends DBOGaasRequest> getDatabaseObjectClass() {
		return DBOGaasRequest.class;
	}

	@Override
	public List<MigratableDatabaseObject<?, ?>> getSecondaryTypes() {
		return List.of(new DBOGaasRequestAccessRequirement());
	}

	@Override
	public int hashCode() {
		return Objects.hash(id, etag, createdBy, createdOn, modifiedOn, state, requestJson);
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (obj == null || getClass() != obj.getClass()) {
			return false;
		}
		DBOGaasRequest other = (DBOGaasRequest) obj;
		return Objects.equals(id, other.id) && Objects.equals(etag, other.etag)
				&& Objects.equals(createdBy, other.createdBy) && Objects.equals(createdOn, other.createdOn)
				&& Objects.equals(modifiedOn, other.modifiedOn) && Objects.equals(state, other.state)
				&& Objects.equals(requestJson, other.requestJson);
	}

	@Override
	public String toString() {
		return "DBOGaasRequest [id=" + id + ", etag=" + etag + ", createdBy=" + createdBy + ", createdOn=" + createdOn
				+ ", modifiedOn=" + modifiedOn + ", state=" + state + "]";
	}
}
