package org.sagebionetworks.identity.audit;

public enum AuditEvent {
	CREDENTIALS, DENIED, LINK, SNAPSHOT_IMPORT, MIGRATED,
	/** The broker created a project's bucket; {@code outcome} names it. */
	BUCKET_CREATED,
	/**
	 * Moving a project's legacy files into its own bucket (ProjectStorageMigration). The operator's tool writes the
	 * steps, with the manifest's SHA-256 in {@code snapshotSha256}: the index, the copy (with the migration session's
	 * ARN), the verification, the swap of each version's file handle, the cut-over and a rollback.
	 */
	MIGRATION_INDEX, MIGRATION_COPY, MIGRATION_VERIFY, MIGRATION_REPOINT, MIGRATION_CUTOVER, MIGRATION_ROLLBACK,
	/** The broker opened or closed a project's bucket to the migration principal; {@code outcome} says which. */
	MIGRATION_WINDOW
}
