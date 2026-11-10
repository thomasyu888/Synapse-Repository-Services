package org.sagebionetworks.repo.manager.gaas.policy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import org.sagebionetworks.repo.manager.gaas.policy.PolicyEvaluationContext.RequirementFacts;
import org.sagebionetworks.repo.model.gaas.DeclaredPurpose;
import org.sagebionetworks.repo.model.gaas.PolicyCheckResult;
import org.sagebionetworks.repo.model.gaas.PolicyOutcome;

/**
 * Compares a declared research purpose with the GA4GH Data Use Ontology terms of the data. Covers
 * the terms the AMPs use; any other term is passed to human review.
 */
public class DuoMatcher {

	public static final String GENERAL_RESEARCH_USE = "DUO:0000042";
	public static final String HEALTH_MEDICAL_BIOMEDICAL = "DUO:0000006";
	public static final String DISEASE_SPECIFIC = "DUO:0000007";
	public static final String PUBLICATION_REQUIRED = "DUO:0000019";
	public static final String USER_SPECIFIC = "DUO:0000026";
	public static final String NON_COMMERCIAL_USE = "DUO:0000046";

	private static final Set<String> MEDICAL_PURPOSES = Set.of(HEALTH_MEDICAL_BIOMEDICAL, DISEASE_SPECIFIC);
	private static final Set<String> KNOWN_TERMS = Set.of(GENERAL_RESEARCH_USE, HEALTH_MEDICAL_BIOMEDICAL, DISEASE_SPECIFIC,
			PUBLICATION_REQUIRED, USER_SPECIFIC, NON_COMMERCIAL_USE);

	static final String CHECK = "Data use terms (DUO)";

	public static List<PolicyCheckResult> match(DeclaredPurpose purpose, RequirementFacts requirement) {
		List<PolicyCheckResult> results = new ArrayList<>();
		Set<String> codes = requirement.dataUseCodes();
		Set<String> purposeCodes = purpose.getPurposeCodes() == null ? Set.of() : Set.copyOf(purpose.getPurposeCodes());
		Set<String> diseases = purpose.getDiseaseCodes() == null ? Set.of() : Set.copyOf(purpose.getDiseaseCodes());
		if (codes.isEmpty()) {
			results.add(result(requirement, PolicyOutcome.REVIEW, "The data has no DUO terms; the DAC must judge the purpose."));
			return results;
		}
		if (codes.contains(HEALTH_MEDICAL_BIOMEDICAL) && purposeCodes.stream().noneMatch(MEDICAL_PURPOSES::contains)) {
			results.add(result(requirement, PolicyOutcome.FAIL, "The data is limited to health, medical or biomedical research (DUO:0000006), and the declared purpose is not."));
		}
		if (codes.contains(DISEASE_SPECIFIC)) {
			Set<String> allowed = requirement.dataUseDiseases();
			if (!purposeCodes.contains(DISEASE_SPECIFIC) || diseases.stream().noneMatch(allowed::contains)) {
				results.add(result(requirement, PolicyOutcome.FAIL, "The data is limited to research on " + allowed
						+ " (DUO:0000007), and the declared diseases are " + diseases + "."));
			}
		}
		if (codes.contains(NON_COMMERCIAL_USE) && Boolean.TRUE.equals(purpose.getIsCommercial())) {
			results.add(result(requirement, PolicyOutcome.FAIL, "The data is for non-commercial use only (DUO:0000046)."));
		}
		if (codes.contains(PUBLICATION_REQUIRED) && !Boolean.TRUE.equals(purpose.getPublicationAcknowledged())) {
			results.add(result(requirement, PolicyOutcome.FAIL, "The data requires publication of results (DUO:0000019), and it was not acknowledged."));
		}
		if (codes.contains(USER_SPECIFIC)) {
			results.add(result(requirement, PolicyOutcome.REVIEW, "Use is limited to approved users (DUO:0000026); the DAC decides."));
		}
		for (String code : codes) {
			if (!KNOWN_TERMS.contains(code)) {
				results.add(result(requirement, PolicyOutcome.REVIEW, "The term " + code + " is not checked automatically; the DAC decides."));
			}
		}
		if (results.isEmpty()) {
			results.add(result(requirement, PolicyOutcome.PASS, "The declared purpose fits the data's terms " + codes + "."));
		}
		return results;
	}

	private static PolicyCheckResult result(RequirementFacts requirement, PolicyOutcome outcome, String message) {
		return new PolicyCheckResult().setCheck(CHECK).setOutcome(outcome).setMessage(message)
				.setAccessRequirementId(requirement.accessRequirementId());
	}
}
