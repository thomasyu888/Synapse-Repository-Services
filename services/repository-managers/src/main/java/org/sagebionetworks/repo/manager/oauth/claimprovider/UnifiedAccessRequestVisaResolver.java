package org.sagebionetworks.repo.manager.oauth.claimprovider;

import java.util.Set;

/**
 * Resolves a GA4GH passport claim value naming a GaaS unified access request to the access
 * requirements the user may receive visas for.
 */
public interface UnifiedAccessRequestVisaResolver {

	/**
	 * @return the IDs of the access requirements granted to the user under the request, or an empty set
	 */
	Set<String> getAccessRequirementIds(Long userId, String requestId);
}
