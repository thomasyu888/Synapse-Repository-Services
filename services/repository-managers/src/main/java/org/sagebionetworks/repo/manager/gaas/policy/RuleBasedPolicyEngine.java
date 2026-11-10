package org.sagebionetworks.repo.manager.gaas.policy;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEvaluationContext.RequirementFacts;
import org.sagebionetworks.repo.model.gaas.DeclaredPurpose;
import org.sagebionetworks.repo.model.gaas.PolicyCheckResult;
import org.sagebionetworks.repo.model.gaas.PolicyEvaluation;
import org.sagebionetworks.repo.model.gaas.PolicyOutcome;
import org.sagebionetworks.repo.model.gaas.PolicyRoute;
import org.springframework.stereotype.Service;

/**
 * The built-in GaaS policy engine: evidence and screening rules, and the DUO comparison of
 * {@link DuoMatcher}. A FAIL rejects the request without human review; everything else goes to the
 * DACs with the checks attached.
 */
@Service("ruleBasedPolicyEngine")
public class RuleBasedPolicyEngine implements PolicyEngine {

	public static final String ENGINE = "synapse-gaas-rules/0.1";

	/**
	 * Countries of concern under NIH NOT-OD-25-083 (the Department of Justice rule on access to
	 * bulk sensitive data), as ISO 3166 alpha-2 codes.
	 */
	public static final Set<String> COUNTRIES_OF_CONCERN = Set.of("CN", "HK", "MO", "CU", "IR", "KP", "RU", "VE");

	static final String CHECK_COUNTRY = "Countries of concern (NOT-OD-25-083)";
	static final String CHECK_SIGNING_OFFICIAL = "Signing official";
	static final String CHECK_CERTIFIED = "Accessors certified";
	static final String CHECK_VALIDATED = "Requester profile validated";
	static final String CHECK_DOCUMENTS = "Required documents";
	static final String CHECK_OPEN_SUBMISSION = "No open submission";

	@Override
	public PolicyEvaluation evaluate(PolicyEvaluationContext context) {
		List<PolicyCheckResult> checks = new ArrayList<>();
		DeclaredPurpose purpose = context.declaredPurpose() == null ? new DeclaredPurpose() : context.declaredPurpose();

		checks.add(countryCheck(purpose));
		checks.add(StringUtils.isBlank(context.signingOfficialName())
				? check(CHECK_SIGNING_OFFICIAL, PolicyOutcome.FAIL, "A signing official must be named.", null)
				: check(CHECK_SIGNING_OFFICIAL, PolicyOutcome.PASS, "Signing official: " + context.signingOfficialName() + ".", null));
		// Profile validation needs ORCID, which not every deployment has, so the DACs weigh it.
		checks.add(context.requesterValidated()
				? check(CHECK_VALIDATED, PolicyOutcome.PASS, "The requester's profile is validated.", null)
				: check(CHECK_VALIDATED, PolicyOutcome.WARN, "The requester's profile is not validated.", null));

		for (RequirementFacts requirement : context.requirements()) {
			String arId = requirement.accessRequirementId();
			if (requirement.certifiedRequired()) {
				List<String> uncertified = context.accessorsCertified().entrySet().stream()
						.filter(e -> !e.getValue()).map(Map.Entry::getKey).sorted().toList();
				checks.add(uncertified.isEmpty()
						? check(CHECK_CERTIFIED, PolicyOutcome.PASS, "Every accessor is a certified user.", arId)
						: check(CHECK_CERTIFIED, PolicyOutcome.FAIL, "These accessors are not certified: " + uncertified + ".", arId));
			}
			List<String> missing = new ArrayList<>();
			if (requirement.ducRequired() && !context.ducProvided()) {
				missing.add("Data Use Certificate");
			}
			if (requirement.irbRequired() && !context.irbProvided()) {
				missing.add("IRB approval");
			}
			if (!missing.isEmpty()) {
				checks.add(check(CHECK_DOCUMENTS, PolicyOutcome.FAIL, requirement.name() + " requires: " + String.join(", ", missing) + ".", arId));
			}
			if (requirement.hasOpenSubmission()) {
				checks.add(check(CHECK_OPEN_SUBMISSION, PolicyOutcome.FAIL,
						"The requester already has a submission under review for " + requirement.name() + ".", arId));
			}
			checks.addAll(DuoMatcher.match(purpose, requirement));
		}

		PolicyOutcome outcome = checks.stream().map(PolicyCheckResult::getOutcome)
				.max(Comparator.comparingInt(RuleBasedPolicyEngine::severity)).orElse(PolicyOutcome.PASS);
		return new PolicyEvaluation()
				.setOutcome(outcome)
				.setRoute(outcome == PolicyOutcome.FAIL ? PolicyRoute.AUTO_REJECT : PolicyRoute.HUMAN_REVIEW)
				.setChecks(checks)
				.setEngine(ENGINE)
				.setEvaluatedOn(new Date());
	}

	private static PolicyCheckResult countryCheck(DeclaredPurpose purpose) {
		String country = StringUtils.upperCase(StringUtils.trimToNull(purpose.getInstitutionCountry()));
		if (country == null) {
			return check(CHECK_COUNTRY, PolicyOutcome.FAIL, "The institution's country must be declared.", null);
		}
		if (COUNTRIES_OF_CONCERN.contains(country)) {
			return check(CHECK_COUNTRY, PolicyOutcome.FAIL, "Institutions in " + country
					+ " are in a country of concern and cannot be given access to controlled data.", null);
		}
		return check(CHECK_COUNTRY, PolicyOutcome.PASS, "The institution is in " + country + ".", null);
	}

	static int severity(PolicyOutcome outcome) {
		return switch (outcome) {
		case PASS -> 0;
		case WARN -> 1;
		case REVIEW -> 2;
		case FAIL -> 3;
		};
	}

	private static PolicyCheckResult check(String name, PolicyOutcome outcome, String message, String arId) {
		return new PolicyCheckResult().setCheck(name).setOutcome(outcome).setMessage(message).setAccessRequirementId(arId);
	}
}
