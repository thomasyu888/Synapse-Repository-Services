package org.sagebionetworks.repo.service.gaas;

import org.sagebionetworks.repo.manager.UserManager;
import org.sagebionetworks.repo.manager.gaas.GaasAssetGuardian;
import org.sagebionetworks.repo.manager.gaas.GaasRequestManager;
import org.sagebionetworks.repo.model.gaas.ComputeActivityCheckRequest;
import org.sagebionetworks.repo.model.gaas.ComputeActivityCheckResponse;
import org.sagebionetworks.repo.model.gaas.CoordinatorActionRequest;
import org.sagebionetworks.repo.model.gaas.DacVoteRequest;
import org.sagebionetworks.repo.model.gaas.DataUseRegisterPage;
import org.sagebionetworks.repo.model.gaas.DerivativeRegistrationRequest;
import org.sagebionetworks.repo.model.gaas.DerivativeRegistrationResponse;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventPage;
import org.sagebionetworks.repo.model.gaas.GaasRequestListRequest;
import org.sagebionetworks.repo.model.gaas.GaasRequestPage;
import org.sagebionetworks.repo.model.gaas.PolicyEvaluation;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.springframework.stereotype.Service;

@Service
public class GaasService {

	private final UserManager userManager;
	private final GaasRequestManager requestManager;
	private final GaasAssetGuardian assetGuardian;

	public GaasService(UserManager userManager, GaasRequestManager requestManager, GaasAssetGuardian assetGuardian) {
		this.userManager = userManager;
		this.requestManager = requestManager;
		this.assetGuardian = assetGuardian;
	}

	public PolicyEvaluation evaluate(Long userId, UnifiedAccessRequest request) {
		return requestManager.evaluate(userManager.getUserInfo(userId), request);
	}

	public UnifiedAccessRequest submit(Long userId, UnifiedAccessRequest request) {
		return requestManager.submit(userManager.getUserInfo(userId), request);
	}

	public UnifiedAccessRequest get(Long userId, String requestId) {
		return requestManager.get(userManager.getUserInfo(userId), requestId);
	}

	public UnifiedAccessRequest cancel(Long userId, String requestId) {
		return requestManager.cancel(userManager.getUserInfo(userId), requestId);
	}

	public GaasRequestPage list(Long userId, GaasRequestListRequest request) {
		return requestManager.list(userManager.getUserInfo(userId), request);
	}

	public UnifiedAccessRequest vote(Long userId, String requestId, DacVoteRequest vote) {
		return requestManager.vote(userManager.getUserInfo(userId), requestId, vote);
	}

	public UnifiedAccessRequest coordinate(Long userId, String requestId, CoordinatorActionRequest action) {
		return requestManager.coordinate(userManager.getUserInfo(userId), requestId, action);
	}

	public GaasAuditEventPage getAuditEvents(Long userId, String requestId, String nextPageToken) {
		return requestManager.getAuditEvents(userManager.getUserInfo(userId), requestId, nextPageToken);
	}

	public DataUseRegisterPage getDataUseRegister(String nextPageToken) {
		return requestManager.getDataUseRegister(nextPageToken);
	}

	public ComputeActivityCheckResponse checkComputeActivity(Long userId, ComputeActivityCheckRequest check) {
		return assetGuardian.checkComputeActivity(userManager.getUserInfo(userId), check);
	}

	public DerivativeRegistrationResponse registerDerivative(Long userId, DerivativeRegistrationRequest registration) {
		return assetGuardian.registerDerivative(userManager.getUserInfo(userId), registration);
	}
}
