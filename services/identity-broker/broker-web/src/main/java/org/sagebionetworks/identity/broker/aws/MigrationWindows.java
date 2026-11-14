package org.sagebionetworks.identity.broker.aws;

/**
 * Whether a project's migration window is open (the broker's {@code MIGRATION_WINDOW} table), so that a bucket or key
 * policy written while it is open keeps admitting the migration principal, after a broker restart too.
 */
@FunctionalInterface
public interface MigrationWindows {

	/** No window is ever open. */
	MigrationWindows NONE = projectId -> false;

	boolean isOpen(String projectId);
}
