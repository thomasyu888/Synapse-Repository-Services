package org.sagebionetworks.repo.manager.gaas.policy;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.sagebionetworks.repo.model.gaas.DeclaredPurpose;

/**
 * The facts a {@link PolicyEngine} decides on.
 *
 * @param requesterId          the requester
 * @param requesterValidated   true if the requester has a validated profile
 * @param accessorsCertified   each accessor's certification
 * @param declaredPurpose      the declared research purpose
 * @param signingOfficialName  the institution's signing official
 * @param ducProvided          true if a Data Use Certificate was attached
 * @param irbProvided          true if an IRB approval was attached
 * @param requirements         the access requirements the request covers
 */
public record PolicyEvaluationContext(String requesterId, boolean requesterValidated, Map<String, Boolean> accessorsCertified,
		DeclaredPurpose declaredPurpose, String signingOfficialName, boolean ducProvided, boolean irbProvided,
		List<RequirementFacts> requirements) {

	/**
	 * @param accessRequirementId the access requirement
	 * @param name                its name
	 * @param certifiedRequired   true if accessors must be certified
	 * @param ducRequired         true if a Data Use Certificate is required
	 * @param irbRequired         true if IRB approval is required
	 * @param hasOpenSubmission   true if the requester already has a submission under review for it
	 * @param dataUseCodes        the DUO terms of the data it governs
	 * @param dataUseDiseases     the MONDO diseases a disease-specific restriction allows
	 */
	public record RequirementFacts(String accessRequirementId, String name, boolean certifiedRequired, boolean ducRequired,
			boolean irbRequired, boolean hasOpenSubmission, Set<String> dataUseCodes, Set<String> dataUseDiseases) {
	}
}
