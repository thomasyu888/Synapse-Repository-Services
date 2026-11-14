package org.sagebionetworks.identity.broker.service;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

import org.sagebionetworks.identity.audit.AuditEntry;
import org.sagebionetworks.identity.audit.AuditEvent;
import org.sagebionetworks.identity.broker.dao.AuditDao;

/**
 * Writes audit rows. A failed allow-row fails the request (no credentials
 * without a record); a failed deny-row is logged and the refusal still goes out.
 */
public class AuditRecorder {

	private static final Logger LOG = System.getLogger(AuditRecorder.class.getName());

	private final AuditDao dao;

	public AuditRecorder(AuditDao dao) {
		this.dao = dao;
	}

	public AuditEntry record(AuditEntry draft) {
		try {
			return dao.append(draft);
		} catch (RuntimeException e) {
			LOG.log(Level.ERROR, "Audit append failed: " + e.getMessage(), e);
			throw new BrokerException(500, BrokerException.AUDIT_FAILED, "The audit log could not be written");
		}
	}

	public void recordDenial(String loginSub, String synapseUserId, String projectId, String entityId,
			String permission, String code) {
		recordQuietly(AuditEntry.draft(AuditEvent.DENIED, loginSub, synapseUserId, projectId, entityId, permission,
				"DENIED", code, null, null));
	}

	/**
	 * Writes a row that must not fail the request it belongs to, such as a denial, or a bucket that now exists
	 * whatever happens next. A failure is logged.
	 */
	public void recordQuietly(AuditEntry draft) {
		try {
			dao.append(draft);
		} catch (RuntimeException e) {
			LOG.log(Level.ERROR, "Audit append for " + draft.event() + " (" + (draft.code() != null ? draft.code()
					: draft.outcome()) + ") failed: " + e.getMessage(), e);
		}
	}
}
