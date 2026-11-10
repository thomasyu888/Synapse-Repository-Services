package org.sagebionetworks.repo.manager.gaas.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEvaluationContext.RequirementFacts;
import org.sagebionetworks.repo.model.gaas.DeclaredPurpose;
import org.sagebionetworks.repo.model.gaas.PolicyCheckResult;
import org.sagebionetworks.repo.model.gaas.PolicyEvaluation;
import org.sagebionetworks.repo.model.gaas.PolicyOutcome;
import org.sagebionetworks.repo.model.gaas.PolicyRoute;

public class RuleBasedPolicyEngineTest {

	private final RuleBasedPolicyEngine engine = new RuleBasedPolicyEngine();

	private static final RequirementFacts GENERAL_USE = new RequirementFacts("2", "AMP-AIM", true, false, false, false,
			Set.of(DuoMatcher.GENERAL_RESEARCH_USE), Set.of());

	private static DeclaredPurpose purpose(String country) {
		return new DeclaredPurpose().setPurposeCodes(List.of(DuoMatcher.GENERAL_RESEARCH_USE)).setInstitutionCountry(country);
	}

	private static PolicyEvaluationContext context(DeclaredPurpose purpose, Map<String, Boolean> certified, List<RequirementFacts> requirements) {
		return new PolicyEvaluationContext("101", false, certified, purpose, "Dr. Signing Official", false, false, requirements);
	}

	private static PolicyCheckResult check(PolicyEvaluation evaluation, String name) {
		return evaluation.getChecks().stream().filter(c -> c.getCheck().equals(name)).findFirst().orElseThrow();
	}

	@Test
	public void testEvaluateWithCleanRequest() {
		// call under test
		PolicyEvaluation evaluation = engine.evaluate(context(purpose("US"), Map.of("101", true), List.of(GENERAL_USE)));
		// The unvalidated profile is only a warning.
		assertEquals(PolicyOutcome.WARN, evaluation.getOutcome());
		assertEquals(PolicyRoute.HUMAN_REVIEW, evaluation.getRoute());
		assertEquals(RuleBasedPolicyEngine.ENGINE, evaluation.getEngine());
		assertEquals(PolicyOutcome.PASS, check(evaluation, RuleBasedPolicyEngine.CHECK_COUNTRY).getOutcome());
	}

	@Test
	public void testEvaluateWithCountryOfConcern() {
		// call under test
		PolicyEvaluation evaluation = engine.evaluate(context(purpose("ru"), Map.of("101", true), List.of(GENERAL_USE)));
		assertEquals(PolicyRoute.AUTO_REJECT, evaluation.getRoute());
		assertEquals(PolicyOutcome.FAIL, check(evaluation, RuleBasedPolicyEngine.CHECK_COUNTRY).getOutcome());
	}

	@Test
	public void testEvaluateWithoutCountry() {
		// call under test
		PolicyEvaluation evaluation = engine.evaluate(context(purpose(null), Map.of("101", true), List.of(GENERAL_USE)));
		assertEquals(PolicyRoute.AUTO_REJECT, evaluation.getRoute());
	}

	@Test
	public void testEvaluateWithUncertifiedAccessor() {
		// call under test
		PolicyEvaluation evaluation = engine.evaluate(context(purpose("US"), Map.of("101", true, "202", false), List.of(GENERAL_USE)));
		assertEquals(PolicyRoute.AUTO_REJECT, evaluation.getRoute());
		assertTrue(check(evaluation, RuleBasedPolicyEngine.CHECK_CERTIFIED).getMessage().contains("202"));
	}

	@Test
	public void testEvaluateWithMissingDocumentsAndOpenSubmission() {
		RequirementFacts strict = new RequirementFacts("3", "AMP-ALS", false, true, true, true, Set.of(DuoMatcher.GENERAL_RESEARCH_USE), Set.of());
		// call under test
		PolicyEvaluation evaluation = engine.evaluate(context(purpose("US"), Map.of("101", true), List.of(strict)));
		assertEquals(PolicyRoute.AUTO_REJECT, evaluation.getRoute());
		assertEquals(PolicyOutcome.FAIL, check(evaluation, RuleBasedPolicyEngine.CHECK_DOCUMENTS).getOutcome());
		assertEquals(PolicyOutcome.FAIL, check(evaluation, RuleBasedPolicyEngine.CHECK_OPEN_SUBMISSION).getOutcome());
	}

	@Test
	public void testEvaluateWithoutSigningOfficial() {
		PolicyEvaluationContext context = new PolicyEvaluationContext("101", true, Map.of("101", true), purpose("US"), " ", false, false, List.of(GENERAL_USE));
		// call under test
		PolicyEvaluation evaluation = engine.evaluate(context);
		assertEquals(PolicyOutcome.FAIL, check(evaluation, RuleBasedPolicyEngine.CHECK_SIGNING_OFFICIAL).getOutcome());
	}
}
