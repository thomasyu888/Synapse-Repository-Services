package org.sagebionetworks.repo.model.dbo.dao.dataaccess;

import java.util.List;

import org.sagebionetworks.repo.model.gaas.GaasAuditEvent;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;

public interface GaasAuditEventDao {

	/**
	 * Record an event. The request may be null for events that do not belong to one.
	 */
	GaasAuditEvent create(String requestId, GaasAuditEventType eventType, Long actorId, String details);

	/**
	 * The events of a request, oldest first.
	 */
	List<GaasAuditEvent> listForRequest(String requestId, long limit, long offset);

	void truncateAll();
}
