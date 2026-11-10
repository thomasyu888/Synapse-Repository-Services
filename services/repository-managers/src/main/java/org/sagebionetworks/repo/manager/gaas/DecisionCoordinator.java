package org.sagebionetworks.repo.manager.gaas;

import java.util.List;
import java.util.stream.Collectors;

import org.sagebionetworks.repo.model.gaas.DacDecision;
import org.sagebionetworks.repo.model.gaas.DacVoteType;
import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.UdarPart;

/**
 * The Federated-DAC decision rules. Each DAC decides its own part; the parts of one request are
 * linked, so no part is granted until every DAC has approved, or until the Central Coordinator
 * releases the request:
 * <ul>
 * <li>any part rejected: the request is escalated to the coordinator and the other parts are held;</li>
 * <li>otherwise any part deferred: the request is on hold until that DAC decides;</li>
 * <li>every part approved: the request is approved and released;</li>
 * <li>otherwise it is in review.</li>
 * </ul>
 */
public class DecisionCoordinator {

	public record Outcome(GaasRequestState state, String reason) {
	}

	public static DacDecision decisionFor(DacVoteType vote) {
		return switch (vote) {
		case APPROVE -> DacDecision.APPROVED;
		case DEFER -> DacDecision.DEFERRED;
		case REJECT -> DacDecision.REJECTED;
		};
	}

	public static Outcome afterVote(List<UdarPart> parts) {
		String rejectedBy = dacsWith(parts, DacDecision.REJECTED);
		if (!rejectedBy.isEmpty()) {
			return new Outcome(GaasRequestState.ESCALATED, rejectedBy
					+ " rejected its part. The linked parts are held until the Central Coordinator releases or rejects the request.");
		}
		String deferredBy = dacsWith(parts, DacDecision.DEFERRED);
		if (!deferredBy.isEmpty()) {
			return new Outcome(GaasRequestState.ON_HOLD, deferredBy + " deferred its decision. The linked parts are held until it decides.");
		}
		if (parts.stream().allMatch(p -> p.getDecision() == DacDecision.APPROVED)) {
			return new Outcome(GaasRequestState.APPROVED, "Every DAC approved.");
		}
		return new Outcome(GaasRequestState.IN_REVIEW, "Waiting for " + dacsWith(parts, DacDecision.PENDING) + ".");
	}

	private static String dacsWith(List<UdarPart> parts, DacDecision decision) {
		return parts.stream().filter(p -> p.getDecision() == decision).map(UdarPart::getDacName).distinct()
				.collect(Collectors.joining(", "));
	}
}
