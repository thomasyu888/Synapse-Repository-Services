package org.sagebionetworks.repo.manager.gaas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.sagebionetworks.repo.model.gaas.DacDecision;
import org.sagebionetworks.repo.model.gaas.DacVoteType;
import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.UdarPart;

public class DecisionCoordinatorTest {

	private static List<UdarPart> parts(DacDecision ad, DacDecision aim, DacDecision als) {
		return List.of(new UdarPart().setDacName("AMP-AD DAC").setDecision(ad), new UdarPart().setDacName("AMP-AIM DAC").setDecision(aim),
				new UdarPart().setDacName("AMP-ALS DAC").setDecision(als));
	}

	@Test
	public void testAfterVoteWithEveryCombination() {
		DacDecision[] all = DacDecision.values();
		for (DacDecision ad : all) {
			for (DacDecision aim : all) {
				for (DacDecision als : all) {
					List<DacDecision> decisions = List.of(ad, aim, als);
					GaasRequestState expected = decisions.contains(DacDecision.REJECTED) ? GaasRequestState.ESCALATED
							: decisions.contains(DacDecision.DEFERRED) ? GaasRequestState.ON_HOLD
							: decisions.stream().allMatch(d -> d == DacDecision.APPROVED) ? GaasRequestState.APPROVED
							: GaasRequestState.IN_REVIEW;
					// call under test
					assertEquals(expected, DecisionCoordinator.afterVote(parts(ad, aim, als)).state(), decisions.toString());
				}
			}
		}
	}

	@Test
	public void testAfterVoteNamesTheDacs() {
		// call under test
		DecisionCoordinator.Outcome outcome = DecisionCoordinator.afterVote(parts(DacDecision.APPROVED, DacDecision.REJECTED, DacDecision.DEFERRED));
		assertEquals(GaasRequestState.ESCALATED, outcome.state());
		assertTrue(outcome.reason().startsWith("AMP-AIM DAC rejected"));
	}

	@Test
	public void testDecisionFor() {
		assertEquals(DacDecision.APPROVED, DecisionCoordinator.decisionFor(DacVoteType.APPROVE));
		assertEquals(DacDecision.DEFERRED, DecisionCoordinator.decisionFor(DacVoteType.DEFER));
		assertEquals(DacDecision.REJECTED, DecisionCoordinator.decisionFor(DacVoteType.REJECT));
	}
}
