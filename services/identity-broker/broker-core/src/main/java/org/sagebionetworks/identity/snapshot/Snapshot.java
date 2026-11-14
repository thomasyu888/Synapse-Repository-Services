package org.sagebionetworks.identity.snapshot;

import java.util.List;

/**
 * The frozen export of Synapse identities: the one moment Synapse is trusted
 * for who a user is. See "Snapshot format" in identity/CONTRACT.md.
 */
public record Snapshot(String createdOn, String source, List<SnapshotUser> users) {
}
