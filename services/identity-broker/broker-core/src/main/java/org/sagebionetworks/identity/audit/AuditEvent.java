package org.sagebionetworks.identity.audit;

public enum AuditEvent {
	CREDENTIALS, DENIED, LINK, SNAPSHOT_IMPORT, MIGRATED,
	/** The broker created a project's bucket; {@code outcome} names it. */
	BUCKET_CREATED
}
