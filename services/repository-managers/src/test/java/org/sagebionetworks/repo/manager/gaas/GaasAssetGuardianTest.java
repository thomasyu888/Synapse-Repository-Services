package org.sagebionetworks.repo.manager.gaas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.manager.EntityAclManager;
import org.sagebionetworks.repo.manager.EntityManager;
import org.sagebionetworks.repo.manager.NodeManager;
import org.sagebionetworks.repo.manager.UserManager;
import org.sagebionetworks.repo.manager.dataaccess.AccessRequirementManager;
import org.sagebionetworks.repo.manager.dataaccess.RestrictionInformationManager;
import org.sagebionetworks.repo.model.AccessRequirementDAO;
import org.sagebionetworks.repo.model.AuthorizationConstants;
import org.sagebionetworks.repo.model.RestrictableObjectType;
import org.sagebionetworks.repo.model.RestrictionFulfillment;
import org.sagebionetworks.repo.model.RestrictionInformationBatchRequest;
import org.sagebionetworks.repo.model.RestrictionInformationBatchResponse;
import org.sagebionetworks.repo.model.RestrictionInformationResponse;
import org.sagebionetworks.repo.model.UnauthorizedException;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.dataaccess.SubmissionState;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasAuditEventDao;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasRequestDao;
import org.sagebionetworks.repo.model.gaas.ComputeActivityCheckRequest;
import org.sagebionetworks.repo.model.gaas.ComputeActivityCheckResponse;
import org.sagebionetworks.repo.model.gaas.GaasAuditEvent;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;
import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.UdarPart;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;

@ExtendWith(MockitoExtension.class)
public class GaasAssetGuardianTest {

	@Mock
	private GaasRequestDao mockRequestDao;
	@Mock
	private GaasAuditEventDao mockAuditDao;
	@Mock
	private AccessRequirementDAO mockAccessRequirementDao;
	@Mock
	private AccessRequirementManager mockAccessRequirementManager;
	@Mock
	private RestrictionInformationManager mockRestrictionInformationManager;
	@Mock
	private EntityManager mockEntityManager;
	@Mock
	private EntityAclManager mockEntityAclManager;
	@Mock
	private NodeManager mockNodeManager;
	@Mock
	private UserManager mockUserManager;

	@InjectMocks
	private GaasAssetGuardian guardian;

	private static final String REQUEST_ID = "7";
	private UserInfo researcher;
	private UnifiedAccessRequest request;

	@BeforeEach
	public void before() {
		researcher = new UserInfo(false, 101L, AuthorizationConstants.DEFAULT_REALM_ID, Set.of(101L));
		request = new UnifiedAccessRequest()
				.setId(REQUEST_ID)
				.setCreatedBy("101")
				.setAccessorIds(List.of("101"))
				.setState(GaasRequestState.PARTIALLY_APPROVED)
				.setExpiresOn(new Date(System.currentTimeMillis() + 3600_000))
				.setDerivativesFolderId("syn99")
				.setDerivativeEntityIds(new ArrayList<>())
				.setParts(List.of(
						new UdarPart().setAccessRequirementId("11").setReleasedState(SubmissionState.APPROVED),
						new UdarPart().setAccessRequirementId("22").setReleasedState(SubmissionState.REJECTED)));
	}

	private static RestrictionInformationResponse restriction(long entityId, long arId, boolean met) {
		return new RestrictionInformationResponse().setObjectId(entityId)
				.setRestrictionDetails(List.of(new RestrictionFulfillment().setAccessRequirementId(arId).setIsMet(met)));
	}

	private void stubRestrictions(List<String> entityIds, RestrictionInformationResponse... responses) {
		when(mockRestrictionInformationManager.getRestrictionInformationBatch(researcher, new RestrictionInformationBatchRequest()
				.setRestrictableObjectType(RestrictableObjectType.ENTITY).setObjectIds(entityIds)))
				.thenReturn(new RestrictionInformationBatchResponse().setRestrictionInformation(List.of(responses)));
	}

	@Test
	public void testCheckComputeActivityWithGrantedData() {
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		stubRestrictions(List.of("syn1"), restriction(1L, 11L, true));
		when(mockAuditDao.create(eq(REQUEST_ID), eq(GaasAuditEventType.COMPUTE_CHECKED), eq(101L), startsWith("Permitted")))
				.thenReturn(new GaasAuditEvent().setId("44"));
		// call under test
		ComputeActivityCheckResponse response = guardian.checkComputeActivity(researcher, new ComputeActivityCheckRequest()
				.setRequestId(REQUEST_ID).setUsedEntityIds(List.of("syn1")).setPurpose("count rows").setOutputParentId("syn99"));
		assertEquals(new ComputeActivityCheckResponse().setPermitted(true).setReasons(List.of()).setAuditEventId("44"), response);
	}

	@Test
	public void testCheckComputeActivityWithDataOutsideTheGrant() {
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		stubRestrictions(List.of("syn1", "syn2"), restriction(1L, 11L, true), restriction(2L, 22L, false));
		when(mockAuditDao.create(eq(REQUEST_ID), eq(GaasAuditEventType.COMPUTE_CHECKED), eq(101L), startsWith("Refused")))
				.thenReturn(new GaasAuditEvent().setId("45"));
		// call under test
		ComputeActivityCheckResponse response = guardian.checkComputeActivity(researcher, new ComputeActivityCheckRequest()
				.setRequestId(REQUEST_ID).setUsedEntityIds(List.of("syn1", "syn2")).setOutputParentId("syn5"));
		assertFalse(response.getPermitted());
		assertEquals(3, response.getReasons().size());
		assertTrue(response.getReasons().get(0).contains("derivatives folder syn99"));
		assertTrue(response.getReasons().get(1).contains("access requirement 22"));
		assertTrue(response.getReasons().get(2).contains("syn2 is not covered"));
	}

	@Test
	public void testCheckComputeActivityWithExpiredAccess() {
		request.setExpiresOn(new Date(System.currentTimeMillis() - 1000));
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		stubRestrictions(List.of("syn1"), restriction(1L, 11L, true));
		when(mockAuditDao.create(any(), any(), any(), any())).thenReturn(new GaasAuditEvent().setId("46"));
		// call under test
		ComputeActivityCheckResponse response = guardian.checkComputeActivity(researcher, new ComputeActivityCheckRequest()
				.setRequestId(REQUEST_ID).setUsedEntityIds(List.of("syn1")).setOutputParentId("syn99"));
		assertFalse(response.getPermitted());
		assertTrue(response.getReasons().get(0).startsWith("Access under this request expired"));
	}

	@Test
	public void testCheckComputeActivityWithStranger() {
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		UserInfo stranger = new UserInfo(false, 999L, AuthorizationConstants.DEFAULT_REALM_ID, Set.of(999L));
		assertThrows(UnauthorizedException.class, () -> {
			// call under test
			guardian.checkComputeActivity(stranger, new ComputeActivityCheckRequest().setRequestId(REQUEST_ID).setUsedEntityIds(List.of("syn1")));
		});
		verify(mockAuditDao, never()).create(any(), any(), any(), any());
	}
}
