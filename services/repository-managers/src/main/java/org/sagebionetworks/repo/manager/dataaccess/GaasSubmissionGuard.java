package org.sagebionetworks.repo.manager.dataaccess;

import org.sagebionetworks.repo.model.dataaccess.SubmissionState;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasRequestDao;
import org.springframework.stereotype.Service;

/**
 * Keeps the linked submissions of a GaaS unified access request together: their DACs decide them
 * as one, so a submission can only change to the state GaaS released it to.
 */
@Service
public class GaasSubmissionGuard {

	private final GaasRequestDao gaasRequestDao;

	public GaasSubmissionGuard(GaasRequestDao gaasRequestDao) {
		this.gaasRequestDao = gaasRequestDao;
	}

	/**
	 * @throws IllegalArgumentException if the submission belongs to a unified access request that has
	 *                                  not released it to the new state
	 */
	public void checkStateChange(String submissionId, SubmissionState newState) {
		gaasRequestDao.getLinkedSubmission(submissionId).ifPresent(linked -> {
			if (linked.releasedState() != newState) {
				throw new IllegalArgumentException("Submission " + submissionId + " belongs to unified access request " + linked.requestId()
						+ ". Its DACs decide it together with the request's other parts, through the GaaS review.");
			}
		});
	}
}
