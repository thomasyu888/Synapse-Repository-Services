package org.sagebionetworks.identity.broker.dao;

import java.time.Instant;
import java.util.Optional;

import org.sagebionetworks.identity.broker.aws.MigrationWindows;

/**
 * The projects whose bucket and key admit the migration principal now (MigrationWindow-ddl.sql): one row per open
 * window. Its history is in the audit log ({@code MIGRATION_WINDOW} rows).
 */
public interface MigrationWindowDao extends MigrationWindows {

	/** @return when the project's window opened, if it is open */
	Optional<Instant> openedOn(String projectId);

	/** @return true if this call opened it, false if it was open already */
	boolean open(String projectId, Instant at);

	/** @return true if this call closed it, false if it was closed already */
	boolean close(String projectId);

	@Override
	default boolean isOpen(String projectId) {
		return openedOn(projectId).isPresent();
	}
}
