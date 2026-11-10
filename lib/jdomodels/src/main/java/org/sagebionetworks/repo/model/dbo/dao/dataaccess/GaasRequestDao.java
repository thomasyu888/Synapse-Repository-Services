package org.sagebionetworks.repo.model.dbo.dao.dataaccess;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.sagebionetworks.repo.web.NotFoundException;

public interface GaasRequestDao {

	/**
	 * Store a new unified request. Assigns its ID, etag, createdOn and modifiedOn.
	 */
	UnifiedAccessRequest create(UnifiedAccessRequest toCreate);

	/**
	 * @throws NotFoundException if there is no such request
	 */
	UnifiedAccessRequest get(String requestId);

	/**
	 * Like {@link #get(String)}, and locks the request's row until the transaction ends.
	 */
	UnifiedAccessRequest getForUpdate(String requestId);

	/**
	 * Store a changed request, with a new etag and modifiedOn, and replace its parts' rows.
	 */
	UnifiedAccessRequest update(UnifiedAccessRequest toUpdate);

	/**
	 * @return the unified request a data access submission belongs to, if any
	 */
	Optional<GaasLinkedSubmission> getLinkedSubmission(String submissionId);

	/**
	 * Requests the user created or is an accessor on, newest first.
	 */
	List<UnifiedAccessRequest> listForUser(Long userId, long limit, long offset);

	/**
	 * Requests in the given states with a part reviewed by one of the given teams, newest first.
	 */
	List<UnifiedAccessRequest> listForDacTeams(Set<Long> teamIds, Set<GaasRequestState> states, long limit, long offset);

	/**
	 * Requests in the given states, newest first.
	 */
	List<UnifiedAccessRequest> listInStates(Set<GaasRequestState> states, long limit, long offset);

	void truncateAll();
}
