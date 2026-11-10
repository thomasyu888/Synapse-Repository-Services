package org.sagebionetworks.repo.model.dbo.dao.dataaccess;

import org.sagebionetworks.repo.model.dataaccess.SubmissionState;

/**
 * A data access submission that belongs to a GaaS unified request.
 *
 * @param requestId     the unified request
 * @param releasedState the state GaaS released the submission to, or null while it is held
 */
public record GaasLinkedSubmission(Long requestId, SubmissionState releasedState) {
}
