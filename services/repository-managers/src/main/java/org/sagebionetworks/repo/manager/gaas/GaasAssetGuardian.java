package org.sagebionetworks.repo.manager.gaas;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.apache.commons.lang3.StringUtils;
import org.sagebionetworks.repo.manager.EntityAclManager;
import org.sagebionetworks.repo.manager.EntityManager;
import org.sagebionetworks.repo.manager.NodeManager;
import org.sagebionetworks.repo.manager.UserManager;
import org.sagebionetworks.repo.manager.dataaccess.AccessRequirementManager;
import org.sagebionetworks.repo.manager.dataaccess.RestrictionInformationManager;
import org.sagebionetworks.repo.model.ACCESS_TYPE;
import org.sagebionetworks.repo.model.AccessControlList;
import org.sagebionetworks.repo.model.AccessRequirement;
import org.sagebionetworks.repo.model.AccessRequirementDAO;
import org.sagebionetworks.repo.model.AuthorizationConstants.BOOTSTRAP_PRINCIPAL;
import org.sagebionetworks.repo.model.Entity;
import org.sagebionetworks.repo.model.Folder;
import org.sagebionetworks.repo.model.Project;
import org.sagebionetworks.repo.model.ResourceAccess;
import org.sagebionetworks.repo.model.RestrictableObjectDescriptor;
import org.sagebionetworks.repo.model.RestrictableObjectType;
import org.sagebionetworks.repo.model.RestrictionFulfillment;
import org.sagebionetworks.repo.model.RestrictionInformationBatchRequest;
import org.sagebionetworks.repo.model.RestrictionInformationResponse;
import org.sagebionetworks.repo.model.UnauthorizedException;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.dataaccess.SubmissionState;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasAuditEventDao;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasRequestDao;
import org.sagebionetworks.repo.model.entity.EntityLookupRequest;
import org.sagebionetworks.repo.model.gaas.ComputeActivityCheckRequest;
import org.sagebionetworks.repo.model.gaas.ComputeActivityCheckResponse;
import org.sagebionetworks.repo.model.gaas.DerivativeRegistrationRequest;
import org.sagebionetworks.repo.model.gaas.DerivativeRegistrationResponse;
import org.sagebionetworks.repo.model.gaas.GaasAuditEvent;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.sagebionetworks.repo.model.jdo.KeyFactory;
import org.sagebionetworks.repo.model.provenance.Activity;
import org.sagebionetworks.repo.model.provenance.UsedEntity;
import org.sagebionetworks.repo.model.util.ModelConstants;
import org.sagebionetworks.repo.transactions.WriteTransaction;
import org.sagebionetworks.repo.web.NotFoundException;
import org.sagebionetworks.util.ValidateArgument;
import org.springframework.stereotype.Service;

/**
 * The GaaS Asset Guardian: what an analysis environment may do with data released under a unified
 * request. It checks compute activities before they run (diagram steps 21 to 23), and takes back
 * derived outputs (step 24) into a per-request folder that carries every approved access
 * requirement, so a derivative has the same protection as its sources.
 */
@Service
public class GaasAssetGuardian {

	public static final String DERIVATIVES_PROJECT_NAME = "AMP Derivatives";

	private static final Set<ACCESS_TYPE> ACCESSOR_PERMISSIONS = Set.of(ACCESS_TYPE.READ, ACCESS_TYPE.DOWNLOAD, ACCESS_TYPE.CREATE, ACCESS_TYPE.UPDATE);
	private static final Set<ACCESS_TYPE> COORDINATOR_PERMISSIONS = Set.of(ACCESS_TYPE.READ, ACCESS_TYPE.DOWNLOAD);

	private final GaasRequestDao requestDao;
	private final GaasAuditEventDao auditDao;
	private final AccessRequirementDAO accessRequirementDao;
	private final AccessRequirementManager accessRequirementManager;
	private final RestrictionInformationManager restrictionInformationManager;
	private final EntityManager entityManager;
	private final EntityAclManager entityAclManager;
	private final NodeManager nodeManager;
	private final UserManager userManager;

	public GaasAssetGuardian(GaasRequestDao requestDao, GaasAuditEventDao auditDao, AccessRequirementDAO accessRequirementDao,
			AccessRequirementManager accessRequirementManager, RestrictionInformationManager restrictionInformationManager,
			EntityManager entityManager, EntityAclManager entityAclManager, NodeManager nodeManager, UserManager userManager) {
		this.requestDao = requestDao;
		this.auditDao = auditDao;
		this.accessRequirementDao = accessRequirementDao;
		this.accessRequirementManager = accessRequirementManager;
		this.restrictionInformationManager = restrictionInformationManager;
		this.entityManager = entityManager;
		this.entityAclManager = entityAclManager;
		this.nodeManager = nodeManager;
		this.userManager = userManager;
	}

	/**
	 * Decide whether a compute activity may run under a request, and record the decision.
	 */
	public ComputeActivityCheckResponse checkComputeActivity(UserInfo user, ComputeActivityCheckRequest check) {
		ValidateArgument.required(check, "check");
		ValidateArgument.required(check.getRequestId(), "requestId");
		ValidateArgument.requiredNotEmpty(check.getUsedEntityIds(), "usedEntityIds");
		UnifiedAccessRequest request = requestDao.get(check.getRequestId());
		checkIsAccessor(user, request);

		List<String> reasons = new ArrayList<>();
		if (!GaasRequestManager.GRANTED_STATES.contains(request.getState())) {
			reasons.add("The request is " + request.getState() + ", not approved.");
		}
		if (request.getExpiresOn() != null && request.getExpiresOn().before(new Date())) {
			reasons.add("Access under this request expired on " + request.getExpiresOn() + ".");
		}
		if (request.getDerivativesFolderId() == null || !request.getDerivativesFolderId().equals(normalize(check.getOutputParentId()))) {
			reasons.add("Outputs must be written to the request's derivatives folder " + request.getDerivativesFolderId() + ".");
		}
		reasons.addAll(coverageProblems(user, request, check.getUsedEntityIds()));

		boolean permitted = reasons.isEmpty();
		GaasAuditEvent event = auditDao.create(request.getId(), GaasAuditEventType.COMPUTE_CHECKED, user.getId(),
				(permitted ? "Permitted" : "Refused") + " \"" + StringUtils.defaultString(check.getPurpose()) + "\" reading "
						+ check.getUsedEntityIds() + (permitted ? "." : ": " + String.join(" ", reasons)));
		return new ComputeActivityCheckResponse().setPermitted(permitted).setReasons(reasons).setAuditEventId(event.getId());
	}

	/**
	 * Take back a derived file. It must be in the request's derivatives folder, and its provenance must
	 * name sources the request covers.
	 */
	@WriteTransaction
	public DerivativeRegistrationResponse registerDerivative(UserInfo user, DerivativeRegistrationRequest registration) {
		ValidateArgument.required(registration, "registration");
		ValidateArgument.required(registration.getRequestId(), "requestId");
		ValidateArgument.required(registration.getEntityId(), "entityId");
		UnifiedAccessRequest request = requestDao.getForUpdate(registration.getRequestId());
		checkIsAccessor(user, request);
		ValidateArgument.requirement(request.getDerivativesFolderId() != null, "The request has no derivatives folder; it was not approved.");

		String entityId = normalize(registration.getEntityId());
		Entity entity = entityManager.getEntity(user, entityId);
		ValidateArgument.requirement(request.getDerivativesFolderId().equals(entity.getParentId()),
				entityId + " must be in the request's derivatives folder " + request.getDerivativesFolderId() + ".");

		List<String> used = usedEntities(user, entityId);
		ValidateArgument.requirement(!used.isEmpty(), entityId + " must name the data it was derived from in its provenance.");
		List<String> problems = coverageProblems(user, request, used);
		ValidateArgument.requirement(problems.isEmpty(), String.join(" ", problems));

		List<String> inherited = restrictionsOf(user, entityId);
		if (!request.getDerivativeEntityIds().contains(entityId)) {
			request.getDerivativeEntityIds().add(entityId);
		}
		requestDao.update(request);
		auditDao.create(request.getId(), GaasAuditEventType.DERIVATIVE_RETURNED, user.getId(),
				entityId + " derived from " + used + " returned; it carries access requirements " + inherited + ".");
		return new DerivativeRegistrationResponse().setEntityId(entityId).setUsedEntityIds(used).setInheritedAccessRequirementIds(inherited);
	}

	/**
	 * Create the folder a released request's derived outputs go to, readable by its accessors, and make
	 * it a subject of every approved access requirement.
	 *
	 * @return the folder's ID
	 */
	@WriteTransaction
	public String createDerivativesFolder(UnifiedAccessRequest request, List<String> approvedArIds) {
		UserInfo admin = userManager.getUserInfo(BOOTSTRAP_PRINCIPAL.THE_ADMIN_USER.getPrincipalId());
		String projectId = getOrCreateDerivativesProject(admin);
		Folder folder = new Folder().setName("UDAR-" + request.getId() + " derivatives").setParentId(projectId)
				.setDescription("Outputs derived under unified access request " + request.getId() + " (\"" + request.getProjectTitle() + "\").");
		String folderId = entityManager.createEntity(admin, folder, null);

		AccessControlList acl = new AccessControlList().setId(folderId).setResourceAccess(new LinkedHashSet<>());
		acl.getResourceAccess().add(new ResourceAccess().setPrincipalId(admin.getId()).setAccessType(ModelConstants.ENTITY_ADMIN_ACCESS_PERMISSIONS));
		acl.getResourceAccess().add(new ResourceAccess().setPrincipalId(BOOTSTRAP_PRINCIPAL.ACCESS_AND_COMPLIANCE_GROUP.getPrincipalId())
				.setAccessType(COORDINATOR_PERMISSIONS));
		for (String accessorId : request.getAccessorIds()) {
			acl.getResourceAccess().add(new ResourceAccess().setPrincipalId(Long.parseLong(accessorId)).setAccessType(ACCESSOR_PERMISSIONS));
		}
		entityAclManager.overrideInheritance(acl, admin);

		RestrictableObjectDescriptor subject = new RestrictableObjectDescriptor().setId(folderId).setType(RestrictableObjectType.ENTITY);
		for (String arId : approvedArIds) {
			AccessRequirement ar = accessRequirementDao.get(arId);
			List<RestrictableObjectDescriptor> subjects = new ArrayList<>(Objects.requireNonNullElse(ar.getSubjectIds(), List.of()));
			subjects.add(subject);
			ar.setSubjectIds(subjects);
			accessRequirementManager.updateAccessRequirement(admin, arId, ar);
		}
		return folderId;
	}

	private String getOrCreateDerivativesProject(UserInfo admin) {
		try {
			return entityManager.lookupChild(admin, new EntityLookupRequest().setEntityName(DERIVATIVES_PROJECT_NAME)).getId();
		} catch (NotFoundException e) {
			Project project = new Project().setName(DERIVATIVES_PROJECT_NAME)
					.setDescription("Outputs returned from analysis environments under GaaS unified access requests.");
			return entityManager.createEntity(admin, project, null);
		}
	}

	// Every entity must have no unmet access requirement, and a governed entity must be governed by one the request granted.
	private List<String> coverageProblems(UserInfo user, UnifiedAccessRequest request, List<String> entityIds) {
		Set<Long> granted = request.getParts().stream().filter(p -> p.getReleasedState() == SubmissionState.APPROVED)
				.map(p -> Long.parseLong(p.getAccessRequirementId())).collect(Collectors.toSet());
		List<String> problems = new ArrayList<>();
		for (RestrictionInformationResponse info : restrictionInformation(user, entityIds)) {
			String entityId = KeyFactory.keyToString(info.getObjectId());
			List<RestrictionFulfillment> details = info.getRestrictionDetails() == null ? List.of() : info.getRestrictionDetails();
			for (RestrictionFulfillment fulfillment : details) {
				if (!Boolean.TRUE.equals(fulfillment.getIsMet())) {
					problems.add(entityId + " needs access requirement " + fulfillment.getAccessRequirementId() + ", which this request has not granted.");
				}
			}
			boolean governedByRequest = details.stream().anyMatch(d -> granted.contains(d.getAccessRequirementId()));
			if (!details.isEmpty() && !governedByRequest) {
				problems.add(entityId + " is not covered by this request.");
			}
		}
		return problems;
	}

	private List<String> restrictionsOf(UserInfo user, String entityId) {
		return restrictionInformation(user, List.of(entityId)).stream()
				.flatMap(info -> info.getRestrictionDetails() == null ? Stream.empty() : info.getRestrictionDetails().stream())
				.map(d -> d.getAccessRequirementId().toString()).distinct().collect(Collectors.toList());
	}

	private List<RestrictionInformationResponse> restrictionInformation(UserInfo user, List<String> entityIds) {
		List<String> ids = entityIds.stream().map(GaasAssetGuardian::normalize).distinct().collect(Collectors.toList());
		return restrictionInformationManager.getRestrictionInformationBatch(user,
				new RestrictionInformationBatchRequest().setRestrictableObjectType(RestrictableObjectType.ENTITY).setObjectIds(ids))
				.getRestrictionInformation();
	}

	private List<String> usedEntities(UserInfo user, String entityId) {
		Activity activity;
		try {
			activity = nodeManager.getActivityForNode(user, entityId, null);
		} catch (NotFoundException | IllegalArgumentException noProvenance) {
			return List.of();
		}
		if (activity == null || activity.getUsed() == null) {
			return List.of();
		}
		return activity.getUsed().stream().filter(UsedEntity.class::isInstance).map(UsedEntity.class::cast)
				.map(u -> normalize(u.getReference().getTargetId())).distinct().collect(Collectors.toList());
	}

	private static void checkIsAccessor(UserInfo user, UnifiedAccessRequest request) {
		String id = user.getId().toString();
		if (!id.equals(request.getCreatedBy()) && !request.getAccessorIds().contains(id)) {
			throw new UnauthorizedException("Only the accessors of unified access request " + request.getId() + " can use it.");
		}
	}

	private static String normalize(String entityId) {
		return entityId == null ? null : KeyFactory.keyToString(KeyFactory.stringToKey(entityId));
	}
}
