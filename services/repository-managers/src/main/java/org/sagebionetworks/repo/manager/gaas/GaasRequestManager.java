package org.sagebionetworks.repo.manager.gaas;

import java.util.ArrayList;
import java.util.Date;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.apache.commons.lang3.StringUtils;
import org.sagebionetworks.repo.manager.UserManager;
import org.sagebionetworks.repo.manager.dataaccess.DataAccessAuthorizationManager;
import org.sagebionetworks.repo.manager.dataaccess.RequestManager;
import org.sagebionetworks.repo.manager.dataaccess.ResearchProjectManager;
import org.sagebionetworks.repo.manager.dataaccess.RestrictionInformationManager;
import org.sagebionetworks.repo.manager.dataaccess.SubmissionManager;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEngine;
import org.sagebionetworks.repo.manager.oauth.claimprovider.UnifiedAccessRequestVisaResolver;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEvaluationContext;
import org.sagebionetworks.repo.manager.gaas.policy.PolicyEvaluationContext.RequirementFacts;
import org.sagebionetworks.repo.manager.verification.VerificationHelper;
import org.sagebionetworks.repo.model.AccessRequirement;
import org.sagebionetworks.repo.model.AccessRequirementDAO;
import org.sagebionetworks.repo.model.AuthorizationConstants.BOOTSTRAP_PRINCIPAL;
import org.sagebionetworks.repo.model.AuthorizationUtils;
import org.sagebionetworks.repo.model.HasExpiration;
import org.sagebionetworks.repo.model.ManagedACTAccessRequirement;
import org.sagebionetworks.repo.model.NextPageToken;
import org.sagebionetworks.repo.model.RestrictableObjectDescriptor;
import org.sagebionetworks.repo.model.RestrictableObjectType;
import org.sagebionetworks.repo.model.RestrictionFulfillment;
import org.sagebionetworks.repo.model.RestrictionInformationBatchRequest;
import org.sagebionetworks.repo.model.RestrictionInformationResponse;
import org.sagebionetworks.repo.model.TeamDAO;
import org.sagebionetworks.repo.model.UnauthorizedException;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.dataaccess.AccessType;
import org.sagebionetworks.repo.model.dataaccess.AccessorChange;
import org.sagebionetworks.repo.model.dataaccess.CreateSubmissionRequest;
import org.sagebionetworks.repo.model.dataaccess.Renewal;
import org.sagebionetworks.repo.model.dataaccess.RequestInterface;
import org.sagebionetworks.repo.model.dataaccess.ResearchProject;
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
import org.sagebionetworks.repo.model.gaas.DataUseRegisterEntry;
import org.sagebionetworks.repo.model.gaas.DataUseRegisterPage;
import org.sagebionetworks.repo.model.gaas.GaasAuditEvent;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventPage;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;
import org.sagebionetworks.repo.model.gaas.GaasRequestListFilter;
import org.sagebionetworks.repo.model.gaas.GaasRequestListRequest;
import org.sagebionetworks.repo.model.gaas.GaasRequestPage;
import org.sagebionetworks.repo.model.gaas.GaasRequestState;
import org.sagebionetworks.repo.model.gaas.PolicyEvaluation;
import org.sagebionetworks.repo.model.gaas.PolicyOutcome;
import org.sagebionetworks.repo.model.gaas.PolicyRoute;
import org.sagebionetworks.repo.model.gaas.UdarPart;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.sagebionetworks.repo.model.jdo.KeyFactory;
import org.sagebionetworks.repo.model.message.TransactionSynchronizationProxy;
import org.sagebionetworks.repo.transactions.WriteTransaction;
import org.sagebionetworks.repo.web.NotFoundException;
import org.sagebionetworks.repo.manager.EntityManager;
import org.sagebionetworks.repo.model.annotation.v2.Annotations;
import org.sagebionetworks.repo.model.annotation.v2.AnnotationsValue;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;

/**
 * Governance-as-a-Service: one Unified Data Access Request (UDAR) for data governed by several
 * managed access requirements, each reviewed by its own DAC (the team holding REVIEW_SUBMISSIONS on
 * the requirement). A request becomes one ordinary data access submission per requirement, so the
 * approvals, GA4GH visas and download checks that already exist apply unchanged. GaaS holds the
 * linked submissions until the Federated-DAC rules ({@link DecisionCoordinator}) release them.
 */
@Service
public class GaasRequestManager implements UnifiedAccessRequestVisaResolver {

	public static final Set<GaasRequestState> FINAL_STATES = EnumSet.of(GaasRequestState.APPROVED,
			GaasRequestState.PARTIALLY_APPROVED, GaasRequestState.REJECTED, GaasRequestState.CANCELLED);
	public static final Set<GaasRequestState> OPEN_STATES = EnumSet.complementOf(EnumSet.copyOf(FINAL_STATES));
	public static final Set<GaasRequestState> GRANTED_STATES = EnumSet.of(GaasRequestState.APPROVED, GaasRequestState.PARTIALLY_APPROVED);
	public static final Set<GaasRequestState> REGISTER_STATES = EnumSet.of(GaasRequestState.APPROVED,
			GaasRequestState.PARTIALLY_APPROVED, GaasRequestState.REJECTED);
	private static final Set<GaasRequestState> COORDINATOR_ACTION_STATES = EnumSet.of(GaasRequestState.ESCALATED,
			GaasRequestState.ON_HOLD, GaasRequestState.IN_REVIEW);

	static final String DATA_USE_CODES = "dataUseCodes";
	static final String DATA_USE_DISEASE = "dataUseDisease";
	private static final long MAX_SUBJECTS = 50;

	private final GaasRequestDao requestDao;
	private final GaasAuditEventDao auditDao;
	private final PolicyEngine policyEngine;
	private final AccessRequirementDAO accessRequirementDao;
	private final RestrictionInformationManager restrictionInformationManager;
	private final DataAccessAuthorizationManager dataAccessAuthorizationManager;
	private final TeamDAO teamDao;
	private final ResearchProjectManager researchProjectManager;
	private final RequestManager requestManager;
	private final SubmissionManager submissionManager;
	private final SubmissionDAO submissionDao;
	private final VerificationDAO verificationDao;
	private final UserManager userManager;
	private final EntityManager entityManager;
	private final GaasNotifier notifier;
	private final GaasAssetGuardian assetGuardian;
	private final TransactionSynchronizationProxy transactionSynchronization;

	public GaasRequestManager(GaasRequestDao requestDao, GaasAuditEventDao auditDao, PolicyEngine policyEngine,
			AccessRequirementDAO accessRequirementDao, RestrictionInformationManager restrictionInformationManager,
			DataAccessAuthorizationManager dataAccessAuthorizationManager, TeamDAO teamDao,
			ResearchProjectManager researchProjectManager, RequestManager requestManager,
			@Qualifier("dataAccessSubmissionManager") SubmissionManager submissionManager, SubmissionDAO submissionDao,
			VerificationDAO verificationDao, UserManager userManager, EntityManager entityManager,
			GaasNotifier notifier, GaasAssetGuardian assetGuardian,
			TransactionSynchronizationProxy transactionSynchronization) {
		this.requestDao = requestDao;
		this.auditDao = auditDao;
		this.policyEngine = policyEngine;
		this.accessRequirementDao = accessRequirementDao;
		this.restrictionInformationManager = restrictionInformationManager;
		this.dataAccessAuthorizationManager = dataAccessAuthorizationManager;
		this.teamDao = teamDao;
		this.researchProjectManager = researchProjectManager;
		this.requestManager = requestManager;
		this.submissionManager = submissionManager;
		this.submissionDao = submissionDao;
		this.verificationDao = verificationDao;
		this.userManager = userManager;
		this.entityManager = entityManager;
		this.notifier = notifier;
		this.assetGuardian = assetGuardian;
		this.transactionSynchronization = transactionSynchronization;
	}

	/**
	 * Run the policy engine on a request without storing anything.
	 */
	public PolicyEvaluation evaluate(UserInfo user, UnifiedAccessRequest request) {
		Prepared prepared = prepare(user, request);
		return prepared.evaluation();
	}

	/**
	 * Submit a unified request (diagram steps 2 to 4 and 6, 8): resolve the selected datasets to their
	 * managed access requirements and DACs, run the policy engine, and either reject the request or
	 * open one data access submission per requirement for the DACs to review.
	 */
	@WriteTransaction
	public UnifiedAccessRequest submit(UserInfo user, UnifiedAccessRequest request) {
		Prepared prepared = prepare(user, request);
		UnifiedAccessRequest toCreate = prepared.request();
		toCreate.setCreatedBy(user.getId().toString());
		toCreate.setPolicyEvaluation(prepared.evaluation());
		toCreate.setVotes(new ArrayList<>());
		toCreate.setDerivativeEntityIds(new ArrayList<>());
		boolean autoReject = prepared.evaluation().getRoute() == PolicyRoute.AUTO_REJECT;
		if (autoReject) {
			toCreate.setState(GaasRequestState.REJECTED);
			toCreate.setStateReason("Rejected by the policy engine: " + failedChecks(prepared.evaluation()));
			toCreate.setDecidedOn(new Date());
		} else {
			toCreate.setState(GaasRequestState.SUBMITTED);
			toCreate.setStateReason("Routed to " + toCreate.getParts().stream().map(UdarPart::getDacName).distinct().collect(Collectors.joining(", ")) + ".");
			for (UdarPart part : toCreate.getParts()) {
				part.setSubmissionId(openSubmission(user, toCreate, part));
			}
		}
		UnifiedAccessRequest created = requestDao.create(toCreate);
		String id = created.getId();
		audit(id, GaasAuditEventType.REQUEST_SUBMITTED, user, "Datasets " + created.getEntityIds() + "; project \"" + created.getProjectTitle() + "\".");
		audit(id, GaasAuditEventType.POLICY_EVALUATED, user, prepared.evaluation().getEngine() + ": " + prepared.evaluation().getOutcome()
				+ ", route " + prepared.evaluation().getRoute() + ".");
		if (autoReject) {
			audit(id, GaasAuditEventType.REQUEST_REJECTED, user, created.getStateReason());
			notifyRequester(created);
		} else {
			for (UdarPart part : created.getParts()) {
				audit(id, GaasAuditEventType.ROUTED_TO_DAC, user, part.getAccessRequirementName() + " routed to " + part.getDacName()
						+ " as submission " + part.getSubmissionId() + ".");
			}
		}
		return viewFor(user, created);
	}

	public UnifiedAccessRequest get(UserInfo user, String requestId) {
		UnifiedAccessRequest request = requestDao.get(requestId);
		checkCanView(user, request);
		return viewFor(user, request);
	}

	/**
	 * A DAC member's vote on their DAC's part (diagram steps 5, 7, 9), then the coordination of all
	 * the DACs' decisions (step 10). When every DAC has approved, the request is released.
	 */
	@WriteTransaction
	public UnifiedAccessRequest vote(UserInfo user, String requestId, DacVoteRequest voteRequest) {
		ValidateArgument.required(voteRequest, "voteRequest");
		ValidateArgument.required(voteRequest.getAccessRequirementId(), "accessRequirementId");
		ValidateArgument.required(voteRequest.getVote(), "vote");
		UnifiedAccessRequest request = requestDao.getForUpdate(requestId);
		ValidateArgument.requirement(OPEN_STATES.contains(request.getState()), "The request is " + request.getState() + " and can no longer be voted on.");
		UdarPart part = request.getParts().stream().filter(p -> p.getAccessRequirementId().equals(voteRequest.getAccessRequirementId()))
				.findFirst().orElseThrow(() -> new IllegalArgumentException("The request does not cover access requirement " + voteRequest.getAccessRequirementId()));
		if (!isMemberOf(user, part.getDacTeamId())) {
			throw new UnauthorizedException("Only members of " + part.getDacName() + " can vote on its part of the request.");
		}
		ValidateArgument.requirement(voteRequest.getVote() == DacVoteType.APPROVE || StringUtils.isNotBlank(voteRequest.getPublicRationale()),
				"A rationale is required to defer or reject.");

		Date now = new Date();
		request.getVotes().add(new DacVote()
				.setVoterId(user.getId().toString())
				.setAccessRequirementId(part.getAccessRequirementId())
				.setDacTeamId(part.getDacTeamId())
				.setVote(voteRequest.getVote())
				.setPublicRationale(voteRequest.getPublicRationale())
				.setPrivateNotes(voteRequest.getPrivateNotes())
				.setFiveSafes(voteRequest.getFiveSafes())
				.setVotedOn(now));
		part.setDecision(DecisionCoordinator.decisionFor(voteRequest.getVote()));
		part.setDecidedOn(now);
		audit(requestId, GaasAuditEventType.VOTE_CAST, user, part.getDacName() + " voted " + voteRequest.getVote() + " on " + part.getAccessRequirementName() + ".");

		GaasRequestState before = request.getState();
		DecisionCoordinator.Outcome outcome = DecisionCoordinator.afterVote(request.getParts());
		if (outcome.state() == GaasRequestState.APPROVED) {
			release(user, request, false, outcome.reason());
		} else {
			request.setState(outcome.state());
			request.setStateReason(outcome.reason());
			if (outcome.state() != before) {
				if (outcome.state() == GaasRequestState.ON_HOLD) {
					audit(requestId, GaasAuditEventType.REQUEST_HELD, user, outcome.reason());
				} else if (outcome.state() == GaasRequestState.ESCALATED) {
					audit(requestId, GaasAuditEventType.REQUEST_ESCALATED, user, outcome.reason());
				}
			}
		}
		return viewFor(user, requestDao.update(request));
	}

	/**
	 * The Central Coordinator's decision on a held or escalated request (diagram step 10).
	 */
	@WriteTransaction
	public UnifiedAccessRequest coordinate(UserInfo user, String requestId, CoordinatorActionRequest action) {
		ValidateArgument.required(action, "action");
		ValidateArgument.required(action.getAction(), "action.action");
		if (!AuthorizationUtils.isACTTeamMemberOrAdmin(user)) {
			throw new UnauthorizedException("Only the Central Coordinator (the Access and Compliance Team) can release or reject a held request.");
		}
		UnifiedAccessRequest request = requestDao.getForUpdate(requestId);
		ValidateArgument.requirement(COORDINATOR_ACTION_STATES.contains(request.getState()),
				"The coordinator can only act on a request that is in review, on hold or escalated; this one is " + request.getState() + ".");
		String reason = StringUtils.defaultIfBlank(action.getReason(), "Decided by the Central Coordinator.");
		release(user, request, action.getAction() == CoordinatorActionType.RELEASE_PARTIAL, reason);
		return viewFor(user, requestDao.update(request));
	}

	@WriteTransaction
	public UnifiedAccessRequest cancel(UserInfo user, String requestId) {
		UnifiedAccessRequest request = requestDao.getForUpdate(requestId);
		if (!request.getCreatedBy().equals(user.getId().toString())) {
			throw new UnauthorizedException("Only the requester can cancel a request.");
		}
		ValidateArgument.requirement(OPEN_STATES.contains(request.getState()), "The request is " + request.getState() + " and can no longer be cancelled.");
		for (UdarPart part : request.getParts()) {
			if (part.getSubmissionId() != null) {
				part.setReleasedState(SubmissionState.CANCELLED);
				submissionManager.cancel(user, part.getSubmissionId());
			}
		}
		request.setState(GaasRequestState.CANCELLED);
		request.setStateReason("Cancelled by the requester.");
		request.setDecidedOn(new Date());
		audit(requestId, GaasAuditEventType.REQUEST_CANCELLED, user, request.getStateReason());
		return viewFor(user, requestDao.update(request));
	}

	public GaasRequestPage list(UserInfo user, GaasRequestListRequest listRequest) {
		ValidateArgument.required(listRequest, "listRequest");
		GaasRequestListFilter filter = Objects.requireNonNullElse(listRequest.getFilter(), GaasRequestListFilter.MINE);
		NextPageToken token = new NextPageToken(listRequest.getNextPageToken());
		List<UnifiedAccessRequest> page = switch (filter) {
		case MINE -> requestDao.listForUser(user.getId(), token.getLimitForQuery(), token.getOffset());
		case DAC_QUEUE -> requestDao.listForDacTeams(user.getGroups(), OPEN_STATES, token.getLimitForQuery(), token.getOffset());
		case COORDINATOR -> {
			if (!AuthorizationUtils.isACTTeamMemberOrAdmin(user)) {
				throw new UnauthorizedException("Only the Access and Compliance Team can list every request.");
			}
			yield requestDao.listInStates(EnumSet.allOf(GaasRequestState.class), token.getLimitForQuery(), token.getOffset());
		}
		};
		String nextPageToken = token.getNextPageTokenForCurrentResults(page);
		return new GaasRequestPage().setResults(page.stream().map(r -> viewFor(user, r)).collect(Collectors.toList()))
				.setNextPageToken(nextPageToken);
	}

	/**
	 * The public Data Use Register (diagram step 25): every decided request, its purpose and each
	 * DAC's decision with vote counts and public rationale. Voters are not named.
	 */
	public DataUseRegisterPage getDataUseRegister(String nextPageToken) {
		NextPageToken token = new NextPageToken(nextPageToken);
		List<UnifiedAccessRequest> page = requestDao.listInStates(REGISTER_STATES, token.getLimitForQuery(), token.getOffset());
		String next = token.getNextPageTokenForCurrentResults(page);
		return new DataUseRegisterPage().setResults(page.stream().map(GaasRequestManager::toRegisterEntry).collect(Collectors.toList()))
				.setNextPageToken(next);
	}

	public GaasAuditEventPage getAuditEvents(UserInfo user, String requestId, String nextPageToken) {
		checkCanView(user, requestDao.get(requestId));
		NextPageToken token = new NextPageToken(nextPageToken);
		List<GaasAuditEvent> page = auditDao.listForRequest(requestId, token.getLimitForQuery(), token.getOffset());
		String next = token.getNextPageTokenForCurrentResults(page);
		return new GaasAuditEventPage().setResults(page).setNextPageToken(next);
	}

	/**
	 * The access requirements of a request that a user may receive GA4GH visas for: the parts that were
	 * released as approved, when the user is one of the request's accessors (diagram step 13).
	 */
	@Override
	public Set<String> getAccessRequirementIds(Long userId, String requestId) {
		UnifiedAccessRequest request;
		try {
			request = requestDao.get(requestId);
		} catch (NotFoundException e) {
			return Set.of();
		}
		if (!isAccessor(userId, request) || !GRANTED_STATES.contains(request.getState())) {
			return Set.of();
		}
		Set<String> arIds = request.getParts().stream().filter(p -> p.getReleasedState() == SubmissionState.APPROVED)
				.map(UdarPart::getAccessRequirementId).collect(Collectors.toCollection(LinkedHashSet::new));
		auditDao.create(requestId, GaasAuditEventType.PASSPORT_ISSUED, userId, "Visas requested for access requirements " + arIds + ".");
		return arIds;
	}

	// Release: apply each DAC's decision to its linked submission, all in one transaction (steps 11 to 15).
	private void release(UserInfo actor, UnifiedAccessRequest request, boolean partial, String reason) {
		// A submission cancelled or changed outside GaaS cannot be released; hold the request instead.
		for (UdarPart part : request.getParts()) {
			SubmissionState current = submissionManager.getSubmission(adminUser(), part.getSubmissionId()).getState();
			if (current != SubmissionState.SUBMITTED) {
				request.setState(GaasRequestState.ON_HOLD);
				request.setStateReason("Submission " + part.getSubmissionId() + " for " + part.getAccessRequirementName() + " is " + current
						+ ", not open, so the request cannot be released.");
				audit(request.getId(), GaasAuditEventType.REQUEST_HELD, actor, request.getStateReason());
				return;
			}
		}
		List<String> approvedArIds = new ArrayList<>();
		for (UdarPart part : request.getParts()) {
			boolean grant = part.getDecision() == DacDecision.APPROVED && (partial || allApproved(request));
			part.setReleasedState(grant ? SubmissionState.APPROVED : SubmissionState.REJECTED);
			if (grant) {
				approvedArIds.add(part.getAccessRequirementId());
			}
		}
		// The hold guard on SubmissionManager reads the released state, so store it first.
		requestDao.update(request);
		UserInfo admin = adminUser();
		for (UdarPart part : request.getParts()) {
			SubmissionStateChangeRequest change = new SubmissionStateChangeRequest().setSubmissionId(part.getSubmissionId())
					.setNewState(part.getReleasedState());
			if (part.getReleasedState() == SubmissionState.REJECTED) {
				change.setRejectedReason(rejectionReason(request, part, reason));
			}
			submissionManager.updateStatus(admin, change);
		}
		Date now = new Date();
		request.setDecidedOn(now);
		if (approvedArIds.isEmpty()) {
			request.setState(GaasRequestState.REJECTED);
			request.setStateReason(reason);
			audit(request.getId(), GaasAuditEventType.REQUEST_REJECTED, actor, reason);
		} else {
			request.setState(approvedArIds.size() == request.getParts().size() ? GaasRequestState.APPROVED : GaasRequestState.PARTIALLY_APPROVED);
			request.setStateReason(reason);
			request.setExpiresOn(expiresOn(approvedArIds, now));
			request.setDerivativesFolderId(assetGuardian.createDerivativesFolder(request, approvedArIds));
			audit(request.getId(), GaasAuditEventType.REQUEST_RELEASED, actor, "Access granted for access requirements " + approvedArIds
					+ "; outputs return to " + request.getDerivativesFolderId() + ".");
		}
		notifyRequester(request);
	}

	private static boolean allApproved(UnifiedAccessRequest request) {
		return request.getParts().stream().allMatch(p -> p.getDecision() == DacDecision.APPROVED);
	}

	private static String rejectionReason(UnifiedAccessRequest request, UdarPart part, String reason) {
		if (part.getDecision() == DacDecision.REJECTED) {
			String rationale = request.getVotes().stream()
					.filter(v -> v.getAccessRequirementId().equals(part.getAccessRequirementId()) && v.getVote() == DacVoteType.REJECT)
					.map(DacVote::getPublicRationale).filter(StringUtils::isNotBlank).reduce((a, b) -> b).orElse("");
			return part.getDacName() + " rejected the request. " + rationale;
		}
		return "The linked unified access request " + request.getId() + " was not approved in full: " + reason;
	}

	private Date expiresOn(List<String> approvedArIds, Date now) {
		Long earliest = null;
		for (String arId : approvedArIds) {
			AccessRequirement ar = accessRequirementDao.get(arId);
			if (ar instanceof HasExpiration expiring && expiring.getExpirationPeriod() != null && expiring.getExpirationPeriod() > 0) {
				long expires = now.getTime() + expiring.getExpirationPeriod();
				earliest = earliest == null ? expires : Math.min(earliest, expires);
			}
		}
		return earliest == null ? null : new Date(earliest);
	}

	// Open the ordinary research project, request and submission for one part.
	private String openSubmission(UserInfo user, UnifiedAccessRequest request, UdarPart part) {
		String arId = part.getAccessRequirementId();
		ResearchProject project = researchProjectManager.getUserOwnResearchProjectForUpdate(user, arId)
				.setProjectLead(request.getProjectLead())
				.setInstitution(request.getInstitution())
				.setIntendedDataUseStatement(request.getIntendedDataUseStatement());
		project = researchProjectManager.createOrUpdate(user, project);

		RequestInterface accessRequest = requestManager.getRequestForUpdate(user, arId);
		AccessType changeType = accessRequest instanceof Renewal ? AccessType.RENEW_ACCESS : AccessType.GAIN_ACCESS;
		accessRequest.setResearchProjectId(project.getId());
		accessRequest.setAccessorChanges(request.getAccessorIds().stream()
				.map(id -> new AccessorChange().setUserId(id).setType(changeType)).collect(Collectors.toList()));
		accessRequest.setDucFileHandleId(request.getDucFileHandleId());
		accessRequest.setIrbFileHandleId(request.getIrbFileHandleId());
		accessRequest = requestManager.createOrUpdate(user, accessRequest);

		return submissionManager.create(user, new CreateSubmissionRequest()
				.setRequestId(accessRequest.getId())
				.setRequestEtag(accessRequest.getEtag())
				.setSubjectId(part.getSubjectIds().get(0))
				.setSubjectType(RestrictableObjectType.ENTITY)).getSubmissionId();
	}

	private record Prepared(UnifiedAccessRequest request, PolicyEvaluation evaluation) {
	}

	// Validate the request, resolve its parts and run the policy engine.
	private Prepared prepare(UserInfo user, UnifiedAccessRequest input) {
		ValidateArgument.required(user, "user");
		ValidateArgument.required(input, "request");
		if (user.isUserAnonymous()) {
			throw new UnauthorizedException("You must sign in to request access.");
		}
		ValidateArgument.requiredNotEmpty(input.getEntityIds(), "entityIds");
		ValidateArgument.requiredNotBlank(input.getProjectTitle(), "projectTitle");
		ValidateArgument.requiredNotBlank(input.getProjectLead(), "projectLead");
		ValidateArgument.requiredNotBlank(input.getInstitution(), "institution");
		ValidateArgument.requiredNotBlank(input.getIntendedDataUseStatement(), "intendedDataUseStatement");
		ValidateArgument.required(input.getDeclaredPurpose(), "declaredPurpose");

		String userId = user.getId().toString();
		Set<String> accessors = new LinkedHashSet<>();
		accessors.add(userId);
		if (input.getAccessorIds() != null) {
			accessors.addAll(input.getAccessorIds());
		}
		List<String> entityIds = input.getEntityIds().stream().map(KeyFactory::stringToKey).map(KeyFactory::keyToString).distinct().toList();

		UnifiedAccessRequest request = new UnifiedAccessRequest()
				.setEntityIds(entityIds)
				.setProjectTitle(input.getProjectTitle())
				.setProjectLead(input.getProjectLead())
				.setInstitution(input.getInstitution())
				.setIntendedDataUseStatement(input.getIntendedDataUseStatement())
				.setDeclaredPurpose(input.getDeclaredPurpose())
				.setAccessorIds(new ArrayList<>(accessors))
				.setDucFileHandleId(input.getDucFileHandleId())
				.setIrbFileHandleId(input.getIrbFileHandleId())
				.setSigningOfficialName(input.getSigningOfficialName())
				.setSigningOfficialEmail(input.getSigningOfficialEmail())
				.setParts(resolveParts(user, entityIds));

		List<RequirementFacts> facts = request.getParts().stream().map(part -> requirementFacts(userId, part)).toList();
		Map<String, Boolean> certified = new LinkedHashMap<>();
		for (String accessorId : accessors) {
			certified.put(accessorId, AuthorizationUtils.isCertifiedUser(userManager.getUserInfo(Long.parseLong(accessorId))));
		}
		PolicyEvaluationContext context = new PolicyEvaluationContext(userId,
				VerificationHelper.isVerified(verificationDao.getCurrentVerificationSubmissionForUser(user.getId())), certified,
				input.getDeclaredPurpose(), input.getSigningOfficialName(), input.getDucFileHandleId() != null,
				input.getIrbFileHandleId() != null, facts);
		return new Prepared(request, policyEngine.evaluate(context));
	}

	// One part per managed access requirement the requester has not yet met on the selected entities.
	private List<UdarPart> resolveParts(UserInfo user, List<String> entityIds) {
		RestrictionInformationBatchRequest batch = new RestrictionInformationBatchRequest()
				.setRestrictableObjectType(RestrictableObjectType.ENTITY).setObjectIds(entityIds);
		Map<String, List<String>> subjectsByAr = new LinkedHashMap<>();
		for (RestrictionInformationResponse info : restrictionInformationManager.getRestrictionInformationBatch(user, batch).getRestrictionInformation()) {
			if (info.getRestrictionDetails() == null) {
				continue;
			}
			for (RestrictionFulfillment fulfillment : info.getRestrictionDetails()) {
				if (!Boolean.TRUE.equals(fulfillment.getIsMet())) {
					subjectsByAr.computeIfAbsent(fulfillment.getAccessRequirementId().toString(), k -> new ArrayList<>())
							.add(KeyFactory.keyToString(info.getObjectId()));
				}
			}
		}
		Map<String, AccessRequirement> managed = new LinkedHashMap<>();
		for (String arId : subjectsByAr.keySet()) {
			AccessRequirement ar = accessRequirementDao.get(arId);
			if (ar instanceof ManagedACTAccessRequirement) {
				managed.put(arId, ar);
			}
		}
		ValidateArgument.requirement(!managed.isEmpty(), "None of the selected datasets needs a managed data access request.");

		Set<Long> arIds = managed.keySet().stream().map(Long::parseLong).collect(Collectors.toSet());
		Map<Long, List<String>> reviewers = dataAccessAuthorizationManager.getAccessRequirementReviewers(arIds);
		List<UdarPart> parts = new ArrayList<>();
		for (AccessRequirement ar : managed.values()) {
			String dacTeamId = dacTeamFor(reviewers.getOrDefault(ar.getId(), List.of()));
			Set<String> codes = new LinkedHashSet<>();
			Set<String> diseases = new LinkedHashSet<>();
			collectDataUseTerms(ar, codes, diseases);
			parts.add(new UdarPart()
					.setAccessRequirementId(ar.getId().toString())
					.setAccessRequirementName(StringUtils.defaultIfBlank(ar.getName(), "Access requirement " + ar.getId()))
					.setDacTeamId(dacTeamId)
					.setDacName(teamDao.get(dacTeamId).getName())
					.setSubjectIds(subjectsByAr.get(ar.getId().toString()))
					.setDataUseCodes(new ArrayList<>(codes))
					.setDecision(DacDecision.PENDING));
		}
		return parts;
	}

	// The DAC is the team holding REVIEW_SUBMISSIONS on the requirement; without one, the ACT reviews.
	private String dacTeamFor(List<String> reviewerPrincipalIds) {
		for (String principalId : reviewerPrincipalIds) {
			try {
				teamDao.get(principalId);
				return principalId;
			} catch (NotFoundException notATeam) {
				// A reviewer can be an individual user; only teams act as DACs.
			}
		}
		return BOOTSTRAP_PRINCIPAL.ACCESS_AND_COMPLIANCE_GROUP.getPrincipalId().toString();
	}

	// The DUO terms of a requirement are the dataUseCodes/dataUseDisease annotations of its entity subjects.
	private void collectDataUseTerms(AccessRequirement ar, Set<String> codes, Set<String> diseases) {
		UserInfo admin = adminUser();
		for (RestrictableObjectDescriptor subject : accessRequirementDao.getSubjects(ar.getId(), MAX_SUBJECTS, 0)) {
			if (subject.getType() != RestrictableObjectType.ENTITY) {
				continue;
			}
			Annotations annotations = entityManager.getAnnotations(admin, subject.getId());
			Map<String, AnnotationsValue> values = annotations.getAnnotations() == null ? Map.of() : annotations.getAnnotations();
			Optional.ofNullable(values.get(DATA_USE_CODES)).map(AnnotationsValue::getValue).ifPresent(codes::addAll);
			Optional.ofNullable(values.get(DATA_USE_DISEASE)).map(AnnotationsValue::getValue).ifPresent(diseases::addAll);
		}
	}

	private RequirementFacts requirementFacts(String userId, UdarPart part) {
		ManagedACTAccessRequirement ar = (ManagedACTAccessRequirement) accessRequirementDao.get(part.getAccessRequirementId());
		Set<String> codes = new LinkedHashSet<>();
		Set<String> diseases = new LinkedHashSet<>();
		collectDataUseTerms(ar, codes, diseases);
		return new RequirementFacts(part.getAccessRequirementId(), part.getAccessRequirementName(),
				Boolean.TRUE.equals(ar.getIsCertifiedUserRequired()), Boolean.TRUE.equals(ar.getIsDUCRequired()),
				Boolean.TRUE.equals(ar.getIsIRBApprovalRequired()),
				submissionDao.hasSubmissionWithState(userId, part.getAccessRequirementId(), SubmissionState.SUBMITTED),
				codes, diseases);
	}

	private void checkCanView(UserInfo user, UnifiedAccessRequest request) {
		if (isReviewer(user, request) || isAccessor(user.getId(), request)) {
			return;
		}
		throw new UnauthorizedException("You do not have access to unified access request " + request.getId() + ".");
	}

	private static boolean isAccessor(Long userId, UnifiedAccessRequest request) {
		String id = userId.toString();
		return id.equals(request.getCreatedBy()) || (request.getAccessorIds() != null && request.getAccessorIds().contains(id));
	}

	private static boolean isReviewer(UserInfo user, UnifiedAccessRequest request) {
		return AuthorizationUtils.isACTTeamMemberOrAdmin(user)
				|| request.getParts().stream().anyMatch(p -> isMemberOf(user, p.getDacTeamId()));
	}

	private static boolean isMemberOf(UserInfo user, String teamId) {
		return user.isAdmin() || user.getGroups().contains(Long.parseLong(teamId));
	}

	// Requesters see the decisions and public rationale, not who voted or the DACs' private notes.
	private static UnifiedAccessRequest viewFor(UserInfo user, UnifiedAccessRequest request) {
		if (isReviewer(user, request) || request.getVotes() == null) {
			return request;
		}
		request.setVotes(request.getVotes().stream().map(v -> new DacVote()
				.setAccessRequirementId(v.getAccessRequirementId())
				.setDacTeamId(v.getDacTeamId())
				.setVote(v.getVote())
				.setPublicRationale(v.getPublicRationale())
				.setVotedOn(v.getVotedOn())).collect(Collectors.toList()));
		return request;
	}

	static DataUseRegisterEntry toRegisterEntry(UnifiedAccessRequest request) {
		List<DataUseRegisterDecision> decisions = new ArrayList<>();
		for (UdarPart part : request.getParts()) {
			Map<DacVoteType, Long> counts = new HashMap<>();
			List<String> rationale = new ArrayList<>();
			for (DacVote vote : request.getVotes()) {
				if (vote.getAccessRequirementId().equals(part.getAccessRequirementId())) {
					counts.merge(vote.getVote(), 1L, Long::sum);
					if (StringUtils.isNotBlank(vote.getPublicRationale())) {
						rationale.add(vote.getPublicRationale());
					}
				}
			}
			decisions.add(new DataUseRegisterDecision()
					.setAccessRequirementId(part.getAccessRequirementId())
					.setAccessRequirementName(part.getAccessRequirementName())
					.setDacName(part.getDacName())
					.setDecision(part.getReleasedState() == SubmissionState.APPROVED ? DacDecision.APPROVED
							: part.getDecision() == DacDecision.PENDING ? DacDecision.REJECTED : part.getDecision())
					.setApproveVotes(counts.getOrDefault(DacVoteType.APPROVE, 0L))
					.setDeferVotes(counts.getOrDefault(DacVoteType.DEFER, 0L))
					.setRejectVotes(counts.getOrDefault(DacVoteType.REJECT, 0L))
					.setPublicRationale(rationale));
		}
		return new DataUseRegisterEntry()
				.setRequestId(request.getId())
				.setState(request.getState())
				.setProjectTitle(request.getProjectTitle())
				.setProjectLead(request.getProjectLead())
				.setInstitution(request.getInstitution())
				.setIntendedDataUseStatement(request.getIntendedDataUseStatement())
				.setDeclaredPurpose(request.getDeclaredPurpose())
				.setSubmittedOn(request.getCreatedOn())
				.setDecidedOn(request.getDecidedOn())
				.setExpiresOn(request.getExpiresOn())
				.setDecisions(decisions)
				.setDerivativeEntityIds(request.getDerivativeEntityIds());
	}

	private static String failedChecks(PolicyEvaluation evaluation) {
		return evaluation.getChecks().stream().filter(c -> c.getOutcome() == PolicyOutcome.FAIL)
				.map(c -> c.getMessage()).collect(Collectors.joining(" "));
	}

	// Steps 12 and 15: tell the requester once the decision is committed, so a failed message cannot undo it.
	private void notifyRequester(UnifiedAccessRequest decided) {
		if (transactionSynchronization.isSynchronizationActive()) {
			transactionSynchronization.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void afterCommit() {
					notifier.sendDecision(decided);
				}
			});
		} else {
			notifier.sendDecision(decided);
		}
	}

	private void audit(String requestId, GaasAuditEventType type, UserInfo actor, String details) {
		auditDao.create(requestId, type, actor.getId(), details);
	}

	private UserInfo adminUser() {
		return userManager.getUserInfo(BOOTSTRAP_PRINCIPAL.THE_ADMIN_USER.getPrincipalId());
	}
}
