package org.sagebionetworks.repo.model.dbo.dao.dataaccess;

import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.sagebionetworks.ids.IdGenerator;
import org.sagebionetworks.ids.IdType;
import org.sagebionetworks.repo.model.dataaccess.SubmissionState;
import org.sagebionetworks.repo.model.dbo.DBOBasicDao;
import org.sagebionetworks.repo.model.jdo.JDOSecondaryPropertyUtils;
import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.UdarPart;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.sagebionetworks.repo.transactions.MandatoryWriteTransaction;
import org.sagebionetworks.repo.transactions.WriteTransaction;
import org.sagebionetworks.repo.web.NotFoundException;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class GaasRequestDaoImpl implements GaasRequestDao {

	private static final RowMapper<UnifiedAccessRequest> REQUEST_MAPPER = (rs, rowNum) -> {
		UnifiedAccessRequest dto = JDOSecondaryPropertyUtils.createObjectFromJSON(UnifiedAccessRequest.class, rs.getString("REQUEST_JSON"));
		// The columns are the source of truth for the fields that are also columns.
		dto.setId(String.valueOf(rs.getLong("ID")));
		dto.setEtag(rs.getString("ETAG"));
		dto.setCreatedBy(String.valueOf(rs.getLong("CREATED_BY")));
		dto.setCreatedOn(new Date(rs.getLong("CREATED_ON")));
		dto.setModifiedOn(new Date(rs.getLong("MODIFIED_ON")));
		dto.setState(GaasRequestState.valueOf(rs.getString("STATE")));
		return dto;
	};

	private final IdGenerator idGenerator;
	private final JdbcTemplate jdbcTemplate;
	private final NamedParameterJdbcTemplate namedJdbcTemplate;
	private final DBOBasicDao basicDao;

	public GaasRequestDaoImpl(IdGenerator idGenerator, JdbcTemplate jdbcTemplate, NamedParameterJdbcTemplate namedJdbcTemplate, DBOBasicDao basicDao) {
		this.idGenerator = idGenerator;
		this.jdbcTemplate = jdbcTemplate;
		this.namedJdbcTemplate = namedJdbcTemplate;
		this.basicDao = basicDao;
	}

	@WriteTransaction
	@Override
	public UnifiedAccessRequest create(UnifiedAccessRequest toCreate) {
		ValidateArgument.required(toCreate, "toCreate");
		ValidateArgument.required(toCreate.getCreatedBy(), "createdBy");
		ValidateArgument.required(toCreate.getState(), "state");
		long now = System.currentTimeMillis();
		toCreate.setId(idGenerator.generateNewId(IdType.GAAS_REQUEST_ID).toString());
		toCreate.setCreatedOn(new Date(now));
		DBOGaasRequest dbo = new DBOGaasRequest();
		dbo.setId(Long.parseLong(toCreate.getId()));
		dbo.setCreatedBy(Long.parseLong(toCreate.getCreatedBy()));
		dbo.setCreatedOn(now);
		write(dbo, toCreate, now);
		basicDao.createNew(dbo);
		writeParts(toCreate);
		return get(toCreate.getId());
	}

	@Override
	public UnifiedAccessRequest get(String requestId) {
		ValidateArgument.required(requestId, "requestId");
		List<UnifiedAccessRequest> results = jdbcTemplate.query("SELECT * FROM GAAS_REQUEST WHERE ID = ?", REQUEST_MAPPER, Long.parseLong(requestId));
		return single(results, requestId);
	}

	@MandatoryWriteTransaction
	@Override
	public UnifiedAccessRequest getForUpdate(String requestId) {
		ValidateArgument.required(requestId, "requestId");
		List<UnifiedAccessRequest> results = jdbcTemplate.query("SELECT * FROM GAAS_REQUEST WHERE ID = ? FOR UPDATE", REQUEST_MAPPER, Long.parseLong(requestId));
		return single(results, requestId);
	}

	@WriteTransaction
	@Override
	public UnifiedAccessRequest update(UnifiedAccessRequest toUpdate) {
		ValidateArgument.required(toUpdate, "toUpdate");
		ValidateArgument.required(toUpdate.getId(), "id");
		long now = System.currentTimeMillis();
		DBOGaasRequest dbo = new DBOGaasRequest();
		dbo.setId(Long.parseLong(toUpdate.getId()));
		dbo.setCreatedBy(Long.parseLong(toUpdate.getCreatedBy()));
		dbo.setCreatedOn(toUpdate.getCreatedOn().getTime());
		write(dbo, toUpdate, now);
		if (!basicDao.update(dbo)) {
			throw new NotFoundException("Unified access request " + toUpdate.getId() + " does not exist");
		}
		jdbcTemplate.update("DELETE FROM GAAS_REQUEST_ACCESS_REQUIREMENT WHERE REQUEST_ID = ?", dbo.getId());
		writeParts(toUpdate);
		return get(toUpdate.getId());
	}

	@Override
	public Optional<GaasLinkedSubmission> getLinkedSubmission(String submissionId) {
		ValidateArgument.required(submissionId, "submissionId");
		List<GaasLinkedSubmission> results = jdbcTemplate.query(
				"SELECT REQUEST_ID, RELEASED_STATE FROM GAAS_REQUEST_ACCESS_REQUIREMENT WHERE SUBMISSION_ID = ?",
				(rs, rowNum) -> {
					String releasedState = rs.getString("RELEASED_STATE");
					return new GaasLinkedSubmission(rs.getLong("REQUEST_ID"), releasedState == null ? null : SubmissionState.valueOf(releasedState));
				}, Long.parseLong(submissionId));
		return results.stream().findFirst();
	}

	@Override
	public List<UnifiedAccessRequest> listForUser(Long userId, long limit, long offset) {
		ValidateArgument.required(userId, "userId");
		return jdbcTemplate.query("SELECT * FROM GAAS_REQUEST WHERE CREATED_BY = ?"
				+ " OR JSON_CONTAINS(REQUEST_JSON->'$.accessorIds', JSON_QUOTE(?))"
				+ " ORDER BY ID DESC LIMIT ? OFFSET ?", REQUEST_MAPPER, userId, userId.toString(), limit, offset);
	}

	@Override
	public List<UnifiedAccessRequest> listForDacTeams(Set<Long> teamIds, Set<GaasRequestState> states, long limit, long offset) {
		ValidateArgument.required(teamIds, "teamIds");
		ValidateArgument.requiredNotEmpty(states, "states");
		if (teamIds.isEmpty()) {
			return List.of();
		}
		MapSqlParameterSource params = new MapSqlParameterSource()
				.addValue("teamIds", teamIds)
				.addValue("states", names(states))
				.addValue("limit", limit)
				.addValue("offset", offset);
		return namedJdbcTemplate.query("SELECT R.* FROM GAAS_REQUEST R WHERE R.STATE IN (:states) AND EXISTS ("
				+ " SELECT 1 FROM GAAS_REQUEST_ACCESS_REQUIREMENT A WHERE A.REQUEST_ID = R.ID AND A.DAC_TEAM_ID IN (:teamIds))"
				+ " ORDER BY R.ID DESC LIMIT :limit OFFSET :offset", params, REQUEST_MAPPER);
	}

	@Override
	public List<UnifiedAccessRequest> listInStates(Set<GaasRequestState> states, long limit, long offset) {
		ValidateArgument.requiredNotEmpty(states, "states");
		MapSqlParameterSource params = new MapSqlParameterSource()
				.addValue("states", names(states))
				.addValue("limit", limit)
				.addValue("offset", offset);
		return namedJdbcTemplate.query("SELECT * FROM GAAS_REQUEST WHERE STATE IN (:states) ORDER BY ID DESC LIMIT :limit OFFSET :offset",
				params, REQUEST_MAPPER);
	}

	@WriteTransaction
	@Override
	public void truncateAll() {
		jdbcTemplate.update("DELETE FROM GAAS_REQUEST WHERE ID > -1");
	}

	private static void write(DBOGaasRequest dbo, UnifiedAccessRequest dto, long now) {
		dto.setEtag(UUID.randomUUID().toString());
		dto.setModifiedOn(new Date(now));
		dbo.setEtag(dto.getEtag());
		dbo.setModifiedOn(now);
		dbo.setState(dto.getState().name());
		dbo.setRequestJson(JDOSecondaryPropertyUtils.createJSONFromObject(dto));
	}

	private void writeParts(UnifiedAccessRequest dto) {
		if (dto.getParts() == null || dto.getParts().isEmpty()) {
			return;
		}
		List<DBOGaasRequestAccessRequirement> rows = dto.getParts().stream().map(part -> toRow(dto.getId(), part)).collect(Collectors.toList());
		basicDao.createBatch(rows);
	}

	private static DBOGaasRequestAccessRequirement toRow(String requestId, UdarPart part) {
		DBOGaasRequestAccessRequirement row = new DBOGaasRequestAccessRequirement();
		row.setRequestId(Long.parseLong(requestId));
		row.setAccessRequirementId(Long.parseLong(part.getAccessRequirementId()));
		row.setDacTeamId(Long.parseLong(part.getDacTeamId()));
		row.setSubmissionId(part.getSubmissionId() == null ? null : Long.parseLong(part.getSubmissionId()));
		row.setReleasedState(part.getReleasedState() == null ? null : part.getReleasedState().name());
		return row;
	}

	private static Set<String> names(Set<GaasRequestState> states) {
		return states.stream().map(Enum::name).collect(Collectors.toSet());
	}

	private static UnifiedAccessRequest single(List<UnifiedAccessRequest> results, String requestId) {
		if (results.isEmpty()) {
			throw new NotFoundException("Unified access request " + requestId + " does not exist");
		}
		return results.get(0);
	}
}
