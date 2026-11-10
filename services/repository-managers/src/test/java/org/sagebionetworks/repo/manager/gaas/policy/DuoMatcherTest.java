package org.sagebionetworks.repo.manager.gaas.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEvaluationContext.RequirementFacts;
import org.sagebionetworks.repo.model.gaas.DeclaredPurpose;
import org.sagebionetworks.repo.model.gaas.PolicyCheckResult;
import org.sagebionetworks.repo.model.gaas.PolicyOutcome;

public class DuoMatcherTest {

	private static final String ALZHEIMER = "MONDO:0004975";
	private static final String ALS = "MONDO:0004976";

	private static RequirementFacts requirement(Set<String> codes, Set<String> diseases) {
		return new RequirementFacts("1", "AMP-AD", true, false, false, false, codes, diseases);
	}

	private static DeclaredPurpose alzheimerResearch() {
		return new DeclaredPurpose().setPurposeCodes(List.of(DuoMatcher.DISEASE_SPECIFIC)).setDiseaseCodes(List.of(ALZHEIMER))
				.setIsCommercial(false).setPublicationAcknowledged(true);
	}

	private static List<PolicyOutcome> outcomes(List<PolicyCheckResult> results) {
		return results.stream().map(PolicyCheckResult::getOutcome).toList();
	}

	@Test
	public void testMatchWithMatchingDisease() {
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(alzheimerResearch(),
				requirement(Set.of(DuoMatcher.DISEASE_SPECIFIC, DuoMatcher.PUBLICATION_REQUIRED), Set.of(ALZHEIMER)));
		assertEquals(List.of(PolicyOutcome.PASS), outcomes(results));
	}

	@Test
	public void testMatchWithOtherDisease() {
		DeclaredPurpose purpose = alzheimerResearch().setDiseaseCodes(List.of(ALS));
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(purpose, requirement(Set.of(DuoMatcher.DISEASE_SPECIFIC), Set.of(ALZHEIMER)));
		assertEquals(List.of(PolicyOutcome.FAIL), outcomes(results));
	}

	@Test
	public void testMatchWithGeneralResearchUse() {
		DeclaredPurpose purpose = new DeclaredPurpose().setPurposeCodes(List.of(DuoMatcher.GENERAL_RESEARCH_USE)).setIsCommercial(true);
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(purpose, requirement(Set.of(DuoMatcher.GENERAL_RESEARCH_USE), Set.of()));
		assertEquals(List.of(PolicyOutcome.PASS), outcomes(results));
	}

	@Test
	public void testMatchWithMedicalOnlyAndNonMedicalPurpose() {
		DeclaredPurpose purpose = new DeclaredPurpose().setPurposeCodes(List.of(DuoMatcher.GENERAL_RESEARCH_USE));
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(purpose, requirement(Set.of(DuoMatcher.HEALTH_MEDICAL_BIOMEDICAL), Set.of()));
		assertEquals(List.of(PolicyOutcome.FAIL), outcomes(results));
	}

	@Test
	public void testMatchWithNonCommercialAndCommercialPurpose() {
		DeclaredPurpose purpose = alzheimerResearch().setIsCommercial(true);
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(purpose,
				requirement(Set.of(DuoMatcher.HEALTH_MEDICAL_BIOMEDICAL, DuoMatcher.NON_COMMERCIAL_USE), Set.of()));
		assertEquals(List.of(PolicyOutcome.FAIL), outcomes(results));
	}

	@Test
	public void testMatchWithPublicationNotAcknowledged() {
		DeclaredPurpose purpose = alzheimerResearch().setPublicationAcknowledged(false);
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(purpose,
				requirement(Set.of(DuoMatcher.DISEASE_SPECIFIC, DuoMatcher.PUBLICATION_REQUIRED), Set.of(ALZHEIMER)));
		assertEquals(List.of(PolicyOutcome.FAIL), outcomes(results));
	}

	@Test
	public void testMatchWithUserSpecificAndUnknownTerms() {
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(alzheimerResearch(), requirement(Set.of(DuoMatcher.USER_SPECIFIC, "DUO:0000099"), Set.of()));
		assertEquals(List.of(PolicyOutcome.REVIEW, PolicyOutcome.REVIEW), outcomes(results));
	}

	@Test
	public void testMatchWithNoTerms() {
		// call under test
		List<PolicyCheckResult> results = DuoMatcher.match(alzheimerResearch(), requirement(Set.of(), Set.of()));
		assertEquals(List.of(PolicyOutcome.REVIEW), outcomes(results));
	}
}
