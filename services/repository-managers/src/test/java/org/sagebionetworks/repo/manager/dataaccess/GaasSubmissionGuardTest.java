package org.sagebionetworks.repo.manager.dataaccess;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.model.dataaccess.SubmissionState;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasLinkedSubmission;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasRequestDao;

@ExtendWith(MockitoExtension.class)
public class GaasSubmissionGuardTest {

	@Mock
	private GaasRequestDao mockGaasRequestDao;

	@InjectMocks
	private GaasSubmissionGuard guard;

	@Test
	public void testCheckStateChangeWithUnlinkedSubmission() {
		when(mockGaasRequestDao.getLinkedSubmission("9")).thenReturn(Optional.empty());
		// call under test
		guard.checkStateChange("9", SubmissionState.APPROVED);
	}

	@Test
	public void testCheckStateChangeWithHeldSubmission() {
		when(mockGaasRequestDao.getLinkedSubmission("9")).thenReturn(Optional.of(new GaasLinkedSubmission(5L, null)));
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			guard.checkStateChange("9", SubmissionState.APPROVED);
		});
	}

	@Test
	public void testCheckStateChangeWithReleasedState() {
		when(mockGaasRequestDao.getLinkedSubmission("9")).thenReturn(Optional.of(new GaasLinkedSubmission(5L, SubmissionState.APPROVED)));
		// call under test
		guard.checkStateChange("9", SubmissionState.APPROVED);
	}

	@Test
	public void testCheckStateChangeWithOtherThanReleasedState() {
		when(mockGaasRequestDao.getLinkedSubmission("9")).thenReturn(Optional.of(new GaasLinkedSubmission(5L, SubmissionState.REJECTED)));
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			guard.checkStateChange("9", SubmissionState.APPROVED);
		});
	}
}
