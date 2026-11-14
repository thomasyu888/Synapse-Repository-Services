package org.sagebionetworks.identity.broker.dao;

import java.util.List;

import org.sagebionetworks.identity.audit.AuditEntry;

public interface AuditDao {

	/** Place a draft at the end of the chain, hash it and store it. */
	AuditEntry append(AuditEntry draft);

	/** Every row, by id. */
	List<AuditEntry> listAll();
}
