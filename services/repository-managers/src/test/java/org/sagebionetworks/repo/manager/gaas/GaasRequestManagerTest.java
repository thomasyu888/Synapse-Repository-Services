package org.sagebionetworks.repo.manager.gaas;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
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
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.sagebionetworks.repo.manager.EntityManager;
import org.sagebionetworks.repo.manager.UserManager;
import org.sagebionetworks.repo.manager.dataaccess.DataAccessAuthorizationManager;
import org.sagebionetworks.repo.manager.dataaccess.RequestManager;
import org.sagebionetworks.repo.manager.dataaccess.ResearchProjectManager;
import org.sagebionetworks.repo.manager.dataaccess.RestrictionInformationManager;
import org.sagebionetworks.repo.manager.dataaccess.SubmissionManager;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEngine;
import org.sagebionetworks.repo.model.AccessRequirementDAO;
import org.sagebionetworks.repo.model.AuthorizationConstants;
import org.sagebionetworks.repo.model.AuthorizationConstants.BOOTSTRAP_PRINCIPAL;
import org.sagebionetworks.repo.model.ManagedACTAccessRequirement;
import org.sagebionetworks.repo.model.TeamDAO;
import org.sagebionetworks.repo.model.UnauthorizedException;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.dataaccess.Submission;
import org.sagebionetworks.repo.model.dataaccess.SubmissionState;
import org.sagebionetworks.repo.model.dataaccess.SubmissionStateChangeRequest;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasAuditEventDao;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasRequestDao;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.SubmissionDAO;
import org.sagebionetworks.repo.model.dbo.verification.VerificationDAO;
import org.sagebionetworks.repo.model.gaas.CoordinatorActionRequest;
import org.sagebionetworks.repo.model.gaas.CoordinatorActionType;
import org.sagebionetworks.repo.model.gaas.DacDecision;
import org.sagebionetworks.repo.model.gaas.DacVote;
import org.sagebionetworks.repo.model.gaas.DacVoteRequest;
import org.sagebionetworks.repo.model.gaas.DacVoteType;
import org.sagebionetworks.repo.model.gaas.DataUseRegisterDecision;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;
import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.UdarPart;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.sagebionetworks.repo.model.message.TransactionSynchronizationProxy;

@ExtendWith(MockitoExtension.class)
public class GaasRequestManagerTest {

	@Mock
	private GaasRequestDao mockRequestDao;
	@Mock
	private GaasAuditEventDao mockAuditDao;
	@Mock
	private PolicyEngine mockPolicyEngine;
	@Mock
	private AccessRequirementDAO mockAccessRequirementDao;
	@Mock
	private RestrictionInformationManager mockRestrictionInformationManager;
	@Mock
	private DataAccessAuthorizationManager mockDataAccessAuthorizationManager;
	@Mock
	private TeamDAO mockTeamDao;
	@Mock
	private ResearchProjectManager mockResearchProjectManager;
	@Mock
	private RequestManager mockRequestManager;
	@Mock
	private SubmissionManager mockSubmissionManager;
	@Mock
	private SubmissionDAO mockSubmissionDao;
	@Mock
	private VerificationDAO mockVerificationDao;
	@Mock
	private UserManager mockUserManager;
	@Mock
	private EntityManager mockEntityManager;
	@Mock
	private GaasNotifier mockNotifier;
	@Mock
	private GaasAssetGuardian mockAssetGuardian;
	@Mock
	private TransactionSynchronizationProxy mockTransactionSynchronization;

	@InjectMocks
	private GaasRequestManager manager;

	private static final String REQUEST_ID = "7";
	private static final String AD_AR = "11";
	private static final String AIM_AR = "22";
	private static final Long AD_DAC = 1001L;
	private static final Long AIM_DAC = 1002L;
	private static final long YEAR_MS = 365L * 24 * 3600 * 1000;

	private UserInfo admin;
	private UserInfo adMember;
	private UserInfo aimMember;
	private UserInfo coordinator;
	private UnifiedAccessRequest request;

	@BeforeEach
	public void before() {
		admin = new UserInfo(true, BOOTSTRAP_PRINCIPAL.THE_ADMIN_USER.getPrincipalId(), AuthorizationConstants.DEFAULT_REALM_ID);
		adMember = new UserInfo(false, 201L, AuthorizationConstants.DEFAULT_REALM_ID, Set.of(201L, AD_DAC));
		aimMember = new UserInfo(false, 202L, AuthorizationConstants.DEFAULT_REALM_ID, Set.of(202L, AIM_DAC));
		coordinator = new UserInfo(false, 300L, AuthorizationConstants.DEFAULT_REALM_ID,
				Set.of(300L, BOOTSTRAP_PRINCIPAL.ACCESS_AND_COMPLIANCE_GROUP.getPrincipalId()));
		request = new UnifiedAccessRequest()
				.setId(REQUEST_ID)
				.setCreatedBy("101")
				.setCreatedOn(new Date())
				.setState(GaasRequestState.SUBMITTED)
				.setProjectTitle("AD-ALS shared mechanisms")
				.setAccessorIds(List.of("101"))
				.setEntityIds(List.of("syn1", "syn2"))
				.setVotes(new ArrayList<>())
				.setDerivativeEntityIds(new ArrayList<>())
				.setParts(List.of(
						part(AD_AR, "AMP-AD controlled access", AD_DAC, "AMP-AD DAC", "501"),
						part(AIM_AR, "AMP-AIM controlled access", AIM_DAC, "AMP-AIM DAC", "502")));
	}

	private static UdarPart part(String arId, String name, Long dacTeamId, String dacName, String submissionId) {
		return new UdarPart().setAccessRequirementId(arId).setAccessRequirementName(name).setDacTeamId(dacTeamId.toString())
				.setDacName(dacName).setSubmissionId(submissionId).setSubjectIds(List.of("syn1")).setDecision(DacDecision.PENDING);
	}

	private static DacVoteRequest vote(String arId, DacVoteType type) {
		return new DacVoteRequest().setAccessRequirementId(arId).setVote(type).setPublicRationale("Five Safes reviewed.");
	}

	private void stubRelease() {
		when(mockUserManager.getUserInfo(BOOTSTRAP_PRINCIPAL.THE_ADMIN_USER.getPrincipalId())).thenReturn(admin);
		when(mockSubmissionManager.getSubmission(eq(admin), any())).thenReturn(new Submission().setState(SubmissionState.SUBMITTED));
		when(mockTransactionSynchronization.isSynchronizationActive()).thenReturn(true);
		when(mockRequestDao.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
	}

	@Test
	public void testVoteWithFirstApproval() {
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		when(mockRequestDao.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
		// call under test
		UnifiedAccessRequest result = manager.vote(adMember, REQUEST_ID, vote(AD_AR, DacVoteType.APPROVE));
		assertEquals(GaasRequestState.IN_REVIEW, result.getState());
		assertEquals(DacDecision.APPROVED, result.getParts().get(0).getDecision());
		assertNull(result.getParts().get(0).getReleasedState());
		verify(mockSubmissionManager, never()).updateStatus(any(), any());
		verify(mockAuditDao).create(eq(REQUEST_ID), eq(GaasAuditEventType.VOTE_CAST), eq(201L), any());
	}

	@Test
	public void testVoteWithLastApprovalReleasesEveryPart() {
		request.getParts().get(0).setDecision(DacDecision.APPROVED);
		request.setState(GaasRequestState.IN_REVIEW);
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		stubRelease();
		when(mockAccessRequirementDao.get(any())).thenReturn(new ManagedACTAccessRequirement().setExpirationPeriod(YEAR_MS));
		when(mockAssetGuardian.createDerivativesFolder(request, List.of(AD_AR, AIM_AR))).thenReturn("syn99");
		// call under test
		UnifiedAccessRequest result = manager.vote(aimMember, REQUEST_ID, vote(AIM_AR, DacVoteType.APPROVE));
		assertEquals(GaasRequestState.APPROVED, result.getState());
		assertEquals("syn99", result.getDerivativesFolderId());
		assertNotNull(result.getExpiresOn());
		assertNotNull(result.getDecidedOn());
		assertTrue(result.getParts().stream().allMatch(p -> p.getReleasedState() == SubmissionState.APPROVED));
		// The released state is stored before the submissions change, so the hold guard lets them through.
		InOrder inOrder = inOrder(mockRequestDao, mockSubmissionManager);
		inOrder.verify(mockRequestDao).update(request);
		inOrder.verify(mockSubmissionManager).updateStatus(admin, new SubmissionStateChangeRequest().setSubmissionId("501").setNewState(SubmissionState.APPROVED));
		inOrder.verify(mockSubmissionManager).updateStatus(admin, new SubmissionStateChangeRequest().setSubmissionId("502").setNewState(SubmissionState.APPROVED));
		verify(mockAuditDao).create(eq(REQUEST_ID), eq(GaasAuditEventType.REQUEST_RELEASED), eq(202L), any());
		verify(mockTransactionSynchronization).registerSynchronization(any());
	}

	@Test
	public void testVoteWithRejectionEscalatesAndHoldsTheOtherParts() {
		request.getParts().get(0).setDecision(DacDecision.APPROVED);
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		when(mockRequestDao.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
		// call under test
		UnifiedAccessRequest result = manager.vote(aimMember, REQUEST_ID, vote(AIM_AR, DacVoteType.REJECT));
		assertEquals(GaasRequestState.ESCALATED, result.getState());
		assertTrue(result.getStateReason().startsWith("AMP-AIM DAC rejected"));
		verify(mockSubmissionManager, never()).updateStatus(any(), any());
		verify(mockAuditDao).create(eq(REQUEST_ID), eq(GaasAuditEventType.REQUEST_ESCALATED), eq(202L), any());
	}

	@Test
	public void testVoteWithDeferral() {
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		when(mockRequestDao.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
		// call under test
		UnifiedAccessRequest result = manager.vote(aimMember, REQUEST_ID, vote(AIM_AR, DacVoteType.DEFER));
		assertEquals(GaasRequestState.ON_HOLD, result.getState());
		verify(mockAuditDao).create(eq(REQUEST_ID), eq(GaasAuditEventType.REQUEST_HELD), eq(202L), any());
	}

	@Test
	public void testVoteWithMemberOfAnotherDac() {
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		assertThrows(UnauthorizedException.class, () -> {
			// call under test
			manager.vote(adMember, REQUEST_ID, vote(AIM_AR, DacVoteType.APPROVE));
		});
		verify(mockRequestDao, never()).update(any());
	}

	@Test
	public void testVoteWithRejectionWithoutRationale() {
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			manager.vote(aimMember, REQUEST_ID, vote(AIM_AR, DacVoteType.REJECT).setPublicRationale(" "));
		});
		verify(mockRequestDao, never()).update(any());
	}

	@Test
	public void testVoteWithDecidedRequest() {
		request.setState(GaasRequestState.APPROVED);
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		assertThrows(IllegalArgumentException.class, () -> {
			// call under test
			manager.vote(adMember, REQUEST_ID, vote(AD_AR, DacVoteType.APPROVE));
		});
	}

	@Test
	public void testCoordinateWithReleasePartial() {
		request.getParts().get(0).setDecision(DacDecision.APPROVED);
		request.getParts().get(1).setDecision(DacDecision.REJECTED);
		request.getVotes().add(new DacVote().setAccessRequirementId(AIM_AR).setVote(DacVoteType.REJECT).setPublicRationale("Out of scope."));
		request.setState(GaasRequestState.ESCALATED);
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		stubRelease();
		when(mockAccessRequirementDao.get(AD_AR)).thenReturn(new ManagedACTAccessRequirement().setExpirationPeriod(YEAR_MS));
		when(mockAssetGuardian.createDerivativesFolder(request, List.of(AD_AR))).thenReturn("syn99");
		// call under test
		UnifiedAccessRequest result = manager.coordinate(coordinator, REQUEST_ID,
				new CoordinatorActionRequest().setAction(CoordinatorActionType.RELEASE_PARTIAL).setReason("Grant AD only."));
		assertEquals(GaasRequestState.PARTIALLY_APPROVED, result.getState());
		assertEquals(SubmissionState.APPROVED, result.getParts().get(0).getReleasedState());
		assertEquals(SubmissionState.REJECTED, result.getParts().get(1).getReleasedState());
		verify(mockSubmissionManager).updateStatus(admin, new SubmissionStateChangeRequest().setSubmissionId("501").setNewState(SubmissionState.APPROVED));
		verify(mockSubmissionManager).updateStatus(admin, new SubmissionStateChangeRequest().setSubmissionId("502")
				.setNewState(SubmissionState.REJECTED).setRejectedReason("AMP-AIM DAC rejected the request. Out of scope."));
	}

	@Test
	public void testCoordinateWithRejectAll() {
		request.getParts().get(0).setDecision(DacDecision.APPROVED);
		request.getParts().get(1).setDecision(DacDecision.REJECTED);
		request.setState(GaasRequestState.ESCALATED);
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		stubRelease();
		// call under test
		UnifiedAccessRequest result = manager.coordinate(coordinator, REQUEST_ID,
				new CoordinatorActionRequest().setAction(CoordinatorActionType.REJECT_ALL).setReason("Rejected as a whole."));
		assertEquals(GaasRequestState.REJECTED, result.getState());
		assertTrue(result.getParts().stream().allMatch(p -> p.getReleasedState() == SubmissionState.REJECTED));
		verify(mockAssetGuardian, never()).createDerivativesFolder(any(), any());
	}

	@Test
	public void testCoordinateWithCancelledSubmissionHoldsTheRequest() {
		request.getParts().get(0).setDecision(DacDecision.APPROVED);
		request.getParts().get(1).setDecision(DacDecision.REJECTED);
		request.setState(GaasRequestState.ESCALATED);
		when(mockRequestDao.getForUpdate(REQUEST_ID)).thenReturn(request);
		when(mockUserManager.getUserInfo(BOOTSTRAP_PRINCIPAL.THE_ADMIN_USER.getPrincipalId())).thenReturn(admin);
		when(mockSubmissionManager.getSubmission(admin, "501")).thenReturn(new Submission().setState(SubmissionState.CANCELLED));
		when(mockRequestDao.update(any())).thenAnswer(invocation -> invocation.getArgument(0));
		// call under test
		UnifiedAccessRequest result = manager.coordinate(coordinator, REQUEST_ID,
				new CoordinatorActionRequest().setAction(CoordinatorActionType.RELEASE_PARTIAL));
		assertEquals(GaasRequestState.ON_HOLD, result.getState());
		verify(mockSubmissionManager, never()).updateStatus(any(), any());
	}

	@Test
	public void testCoordinateWithoutAct() {
		assertThrows(UnauthorizedException.class, () -> {
			// call under test
			manager.coordinate(adMember, REQUEST_ID, new CoordinatorActionRequest().setAction(CoordinatorActionType.REJECT_ALL));
		});
		verify(mockRequestDao, never()).getForUpdate(any());
	}

	@Test
	public void testGetAccessRequirementIdsWithAccessor() {
		request.setState(GaasRequestState.PARTIALLY_APPROVED);
		request.getParts().get(0).setReleasedState(SubmissionState.APPROVED);
		request.getParts().get(1).setReleasedState(SubmissionState.REJECTED);
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		// call under test
		assertEquals(Set.of(AD_AR), manager.getAccessRequirementIds(101L, REQUEST_ID));
		verify(mockAuditDao).create(eq(REQUEST_ID), eq(GaasAuditEventType.PASSPORT_ISSUED), eq(101L), any());
	}

	@Test
	public void testGetAccessRequirementIdsWithOtherUser() {
		request.setState(GaasRequestState.APPROVED);
		request.getParts().get(0).setReleasedState(SubmissionState.APPROVED);
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		// call under test
		assertEquals(Set.of(), manager.getAccessRequirementIds(999L, REQUEST_ID));
		verify(mockAuditDao, never()).create(any(), any(), any(), any());
	}

	@Test
	public void testGetHidesVotersFromTheRequester() {
		request.getVotes().add(new DacVote().setVoterId("201").setAccessRequirementId(AD_AR).setVote(DacVoteType.APPROVE)
				.setPublicRationale("Fine.").setPrivateNotes("Checked the PI."));
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		UserInfo requester = new UserInfo(false, 101L, AuthorizationConstants.DEFAULT_REALM_ID, Set.of(101L));
		// call under test
		UnifiedAccessRequest result = manager.get(requester, REQUEST_ID);
		assertEquals(new DacVote().setAccessRequirementId(AD_AR).setVote(DacVoteType.APPROVE).setPublicRationale("Fine."), result.getVotes().get(0));
	}

	@Test
	public void testGetWithStranger() {
		when(mockRequestDao.get(REQUEST_ID)).thenReturn(request);
		UserInfo stranger = new UserInfo(false, 999L, AuthorizationConstants.DEFAULT_REALM_ID, Set.of(999L));
		assertThrows(UnauthorizedException.class, () -> {
			// call under test
			manager.get(stranger, REQUEST_ID);
		});
	}

	@Test
	public void testToRegisterEntry() {
		request.setState(GaasRequestState.PARTIALLY_APPROVED);
		request.getParts().get(0).setDecision(DacDecision.APPROVED).setReleasedState(SubmissionState.APPROVED);
		request.getParts().get(1).setDecision(DacDecision.REJECTED).setReleasedState(SubmissionState.REJECTED);
		request.getVotes().add(new DacVote().setVoterId("201").setAccessRequirementId(AD_AR).setVote(DacVoteType.APPROVE).setPublicRationale("Fits DUO:0000007."));
		request.getVotes().add(new DacVote().setVoterId("202").setAccessRequirementId(AIM_AR).setVote(DacVoteType.DEFER).setPublicRationale("Need the protocol."));
		request.getVotes().add(new DacVote().setVoterId("202").setAccessRequirementId(AIM_AR).setVote(DacVoteType.REJECT).setPublicRationale("Out of scope."));
		// call under test
		List<DataUseRegisterDecision> decisions = GaasRequestManager.toRegisterEntry(request).getDecisions();
		assertEquals(new DataUseRegisterDecision().setAccessRequirementId(AD_AR).setAccessRequirementName("AMP-AD controlled access")
				.setDacName("AMP-AD DAC").setDecision(DacDecision.APPROVED).setApproveVotes(1L).setDeferVotes(0L).setRejectVotes(0L)
				.setPublicRationale(List.of("Fits DUO:0000007.")), decisions.get(0));
		assertEquals(new DataUseRegisterDecision().setAccessRequirementId(AIM_AR).setAccessRequirementName("AMP-AIM controlled access")
				.setDacName("AMP-AIM DAC").setDecision(DacDecision.REJECTED).setApproveVotes(0L).setDeferVotes(1L).setRejectVotes(1L)
				.setPublicRationale(List.of("Need the protocol.", "Out of scope.")), decisions.get(1));
	}
}
