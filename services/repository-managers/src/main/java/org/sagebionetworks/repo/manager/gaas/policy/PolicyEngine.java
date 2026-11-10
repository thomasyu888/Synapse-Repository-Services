package org.sagebionetworks.repo.manager.gaas.policy;

import org.sagebionetworks.repo.model.gaas.PolicyEvaluation;

/**
 * Evaluates the evidence of a unified data access request and decides whether it goes to human
 * review. Implementations must be pure: everything they need is in the context, so an external
 * engine (for example one based on the MLCommons policy work) can replace the built-in rules.
 */
public interface PolicyEngine {

	PolicyEvaluation evaluate(PolicyEvaluationContext context);
}
