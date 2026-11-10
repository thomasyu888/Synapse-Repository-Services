package org.sagebionetworks.repo.web.controller;

import static org.sagebionetworks.repo.model.oauth.OAuthScope.download;
import static org.sagebionetworks.repo.model.oauth.OAuthScope.modify;
import static org.sagebionetworks.repo.model.oauth.OAuthScope.view;

import org.sagebionetworks.repo.model.AuthorizationConstants;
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
import org.sagebionetworks.repo.service.ServiceProvider;
import org.sagebionetworks.repo.web.RequiredScope;
import org.sagebionetworks.repo.web.UrlHelpers;
import org.sagebionetworks.repo.web.rest.doc.ControllerInfo;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;
import org.springframework.web.bind.annotation.ResponseStatus;

/**
 * <p>Governance-as-a-Service (GaaS): one Unified Data Access Request for controlled data governed by
 * several access requirements, each reviewed by its own Data Access Committee (DAC).</p>
 * <p>A requester submits one
 * <a href="${org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest}">UnifiedAccessRequest</a>
 * naming the datasets and the research project. A policy engine checks the evidence, then each part
 * goes to the DAC that holds REVIEW_SUBMISSIONS on its access requirement. The parts are linked: no
 * part is granted until every DAC approves, or until the Central Coordinator (the Access and
 * Compliance Team) releases the request. Decided requests are published in a public Data Use
 * Register.</p>
 * <p>Approved access is conveyed as GA4GH visas: request the <code>ga4gh_passport_v1</code> claim with
 * the value <code>{repo endpoint}/repo/v1/unifiedAccessRequest/{id}</code>. Analysis environments
 * check compute activities with the Asset Guardian and return derived files to the request's
 * derivatives folder, where they inherit the approved access requirements.</p>
 */
@ControllerInfo(displayName = "Governance-as-a-Service", path = "repo/v1")
@Controller
@RequestMapping(UrlHelpers.REPO_PATH)
public class GaasController {

	@Autowired
	ServiceProvider serviceProvider;

	/**
	 * Run the policy engine on a request without submitting it.
	 */
	@RequiredScope({ view })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_EVALUATION, method = RequestMethod.POST)
	public @ResponseBody PolicyEvaluation evaluate(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@RequestBody UnifiedAccessRequest request) {
		return serviceProvider.getGaasService().evaluate(userId, request);
	}

	/**
	 * Submit a unified data access request. It is rejected at once if a policy check fails; otherwise
	 * one data access submission is opened per access requirement and routed to its DAC.
	 */
	@RequiredScope({ view, modify })
	@ResponseStatus(HttpStatus.CREATED)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST, method = RequestMethod.POST)
	public @ResponseBody UnifiedAccessRequest submit(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@RequestBody UnifiedAccessRequest request) {
		return serviceProvider.getGaasService().submit(userId, request);
	}

	/**
	 * Get a unified request. Visible to its requester and accessors, the DACs reviewing it and the ACT.
	 */
	@RequiredScope({ view })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_ID, method = RequestMethod.GET)
	public @ResponseBody UnifiedAccessRequest get(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@PathVariable String requestId) {
		return serviceProvider.getGaasService().get(userId, requestId);
	}

	/**
	 * Cancel an undecided request and its submissions. Only the requester can cancel.
	 */
	@RequiredScope({ view, modify })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_ID_CANCELLATION, method = RequestMethod.POST)
	public @ResponseBody UnifiedAccessRequest cancel(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@PathVariable String requestId) {
		return serviceProvider.getGaasService().cancel(userId, requestId);
	}

	/**
	 * List the caller's requests, the requests waiting for the caller's DACs, or (ACT only) every request.
	 */
	@RequiredScope({ view })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_LIST, method = RequestMethod.POST)
	public @ResponseBody GaasRequestPage list(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@RequestBody GaasRequestListRequest request) {
		return serviceProvider.getGaasService().list(userId, request);
	}

	/**
	 * Vote on a DAC's part of a request. Only members of that DAC can vote; the latest vote is the DAC's
	 * decision. When every DAC has approved, access is granted for every part.
	 */
	@RequiredScope({ view, modify })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_ID_VOTE, method = RequestMethod.POST)
	public @ResponseBody UnifiedAccessRequest vote(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@PathVariable String requestId, @RequestBody DacVoteRequest vote) {
		return serviceProvider.getGaasService().vote(userId, requestId, vote);
	}

	/**
	 * The Central Coordinator's decision on a held or escalated request: grant the approved parts and
	 * reject the others, or reject every part. ACT only.
	 */
	@RequiredScope({ view, modify })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_ID_COORDINATION, method = RequestMethod.POST)
	public @ResponseBody UnifiedAccessRequest coordinate(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@PathVariable String requestId, @RequestBody CoordinatorActionRequest action) {
		return serviceProvider.getGaasService().coordinate(userId, requestId, action);
	}

	/**
	 * The audit record of a request, oldest first.
	 */
	@RequiredScope({ view })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REQUEST_ID_AUDIT, method = RequestMethod.GET)
	public @ResponseBody GaasAuditEventPage getAuditEvents(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@PathVariable String requestId,
			@RequestParam(value = UrlHelpers.NEXT_PAGE_TOKEN_PARAM, required = false) String nextPageToken) {
		return serviceProvider.getGaasService().getAuditEvents(userId, requestId, nextPageToken);
	}

	/**
	 * The public Data Use Register: every decided request, its purpose and each DAC's decision. No
	 * authentication is required.
	 */
	@RequiredScope({ view })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_REGISTER, method = RequestMethod.GET)
	public @ResponseBody DataUseRegisterPage getDataUseRegister(
			@RequestParam(value = UrlHelpers.NEXT_PAGE_TOKEN_PARAM, required = false) String nextPageToken) {
		return serviceProvider.getGaasService().getDataUseRegister(nextPageToken);
	}

	/**
	 * Ask the Asset Guardian whether a compute activity may run under a request. The decision is recorded.
	 */
	@RequiredScope({ view, download })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_ASSET_GUARDIAN_CHECK, method = RequestMethod.POST)
	public @ResponseBody ComputeActivityCheckResponse checkComputeActivity(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@RequestBody ComputeActivityCheckRequest check) {
		return serviceProvider.getGaasService().checkComputeActivity(userId, check);
	}

	/**
	 * Return a derived file under a request. The file must be in the request's derivatives folder and
	 * name its sources in its provenance; it carries the request's approved access requirements.
	 */
	@RequiredScope({ view, modify })
	@ResponseStatus(HttpStatus.OK)
	@RequestMapping(value = UrlHelpers.GAAS_DERIVATIVE, method = RequestMethod.POST)
	public @ResponseBody DerivativeRegistrationResponse registerDerivative(@RequestParam(value = AuthorizationConstants.USER_ID_PARAM) Long userId,
			@RequestBody DerivativeRegistrationRequest registration) {
		return serviceProvider.getGaasService().registerDerivative(userId, registration);
	}
}
