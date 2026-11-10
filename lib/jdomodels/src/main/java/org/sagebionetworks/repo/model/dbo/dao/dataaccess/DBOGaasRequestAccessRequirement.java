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
 * One access requirement covered by a {@link DBOGaasRequest}: the DAC that reviews it, the data
 * access submission created for it, and the state GaaS released that submission to.
 */
public class DBOGaasRequestAccessRequirement implements MigratableDatabaseObject<DBOGaasRequestAccessRequirement, DBOGaasRequestAccessRequirement> {

	private static final FieldColumn[] FIELDS = new FieldColumn[] {
			new FieldColumn("requestId", SqlConstants.COL_GAAS_REQUEST_AR_REQUEST_ID, true).withIsBackupId(true),
			new FieldColumn("accessRequirementId", SqlConstants.COL_GAAS_REQUEST_AR_ACCESS_REQUIREMENT_ID, true),
			new FieldColumn("dacTeamId", SqlConstants.COL_GAAS_REQUEST_AR_DAC_TEAM_ID),
			new FieldColumn("submissionId", SqlConstants.COL_GAAS_REQUEST_AR_SUBMISSION_ID),
			new FieldColumn("releasedState", SqlConstants.COL_GAAS_REQUEST_AR_RELEASED_STATE)
	};

	private static final TableMapping<DBOGaasRequestAccessRequirement> TABLE_MAPPING = new TableMapping<DBOGaasRequestAccessRequirement>() {

		@Override
		public DBOGaasRequestAccessRequirement mapRow(ResultSet rs, int rowNum) throws SQLException {
			DBOGaasRequestAccessRequirement dbo = new DBOGaasRequestAccessRequirement();
			dbo.setRequestId(rs.getLong(SqlConstants.COL_GAAS_REQUEST_AR_REQUEST_ID));
			dbo.setAccessRequirementId(rs.getLong(SqlConstants.COL_GAAS_REQUEST_AR_ACCESS_REQUIREMENT_ID));
			dbo.setDacTeamId(rs.getLong(SqlConstants.COL_GAAS_REQUEST_AR_DAC_TEAM_ID));
			long submissionId = rs.getLong(SqlConstants.COL_GAAS_REQUEST_AR_SUBMISSION_ID);
			dbo.setSubmissionId(rs.wasNull() ? null : submissionId);
			dbo.setReleasedState(rs.getString(SqlConstants.COL_GAAS_REQUEST_AR_RELEASED_STATE));
			return dbo;
		}

		@Override
		public String getTableName() {
			return SqlConstants.TABLE_GAAS_REQUEST_AR;
		}

		@Override
		public String getDDLFileName() {
			return SqlConstants.DDL_GAAS_REQUEST_AR;
		}

		@Override
		public FieldColumn[] getFieldColumns() {
			return FIELDS;
		}

		@Override
		public Class<? extends DBOGaasRequestAccessRequirement> getDBOClass() {
			return DBOGaasRequestAccessRequirement.class;
		}
	};

	private static final MigratableTableTranslation<DBOGaasRequestAccessRequirement, DBOGaasRequestAccessRequirement> MIGRATION_TRANSLATOR = new BasicMigratableTableTranslation<>();

	private Long requestId;
	private Long accessRequirementId;
	private Long dacTeamId;
	private Long submissionId;
	private String releasedState;

	public Long getRequestId() {
		return requestId;
	}

	public void setRequestId(Long requestId) {
		this.requestId = requestId;
	}

	public Long getAccessRequirementId() {
		return accessRequirementId;
	}

	public void setAccessRequirementId(Long accessRequirementId) {
		this.accessRequirementId = accessRequirementId;
	}

	public Long getDacTeamId() {
		return dacTeamId;
	}

	public void setDacTeamId(Long dacTeamId) {
		this.dacTeamId = dacTeamId;
	}

	public Long getSubmissionId() {
		return submissionId;
	}

	public void setSubmissionId(Long submissionId) {
		this.submissionId = submissionId;
	}

	public String getReleasedState() {
		return releasedState;
	}

	public void setReleasedState(String releasedState) {
		this.releasedState = releasedState;
	}

	@Override
	public TableMapping<DBOGaasRequestAccessRequirement> getTableMapping() {
		return TABLE_MAPPING;
	}

	@Override
	public MigrationType getMigratableTableType() {
		return MigrationType.GAAS_REQUEST_ACCESS_REQUIREMENT;
	}

	@Override
	public MigratableTableTranslation<DBOGaasRequestAccessRequirement, DBOGaasRequestAccessRequirement> getTranslator() {
		return MIGRATION_TRANSLATOR;
	}

	@Override
	public Class<? extends DBOGaasRequestAccessRequirement> getBackupClass() {
		return DBOGaasRequestAccessRequirement.class;
	}

	@Override
	public Class<? extends DBOGaasRequestAccessRequirement> getDatabaseObjectClass() {
		return DBOGaasRequestAccessRequirement.class;
	}

	@Override
	public List<MigratableDatabaseObject<?, ?>> getSecondaryTypes() {
		return null;
	}

	@Override
	public int hashCode() {
		return Objects.hash(requestId, accessRequirementId, dacTeamId, submissionId, releasedState);
	}

	@Override
	public boolean equals(Object obj) {
		if (this == obj) {
			return true;
		}
		if (obj == null || getClass() != obj.getClass()) {
			return false;
		}
		DBOGaasRequestAccessRequirement other = (DBOGaasRequestAccessRequirement) obj;
		return Objects.equals(requestId, other.requestId) && Objects.equals(accessRequirementId, other.accessRequirementId)
				&& Objects.equals(dacTeamId, other.dacTeamId) && Objects.equals(submissionId, other.submissionId)
				&& Objects.equals(releasedState, other.releasedState);
	}

	@Override
	public String toString() {
		return "DBOGaasRequestAccessRequirement [requestId=" + requestId + ", accessRequirementId=" + accessRequirementId
				+ ", dacTeamId=" + dacTeamId + ", submissionId=" + submissionId + ", releasedState=" + releasedState + "]";
	}
}
