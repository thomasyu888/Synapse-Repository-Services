package org.sagebionetworks.identity.synapse;

/** The parts of UserEntityPermissions the broker reads. */
public record EntityPermissions(boolean canDownload, boolean canUpload) {
}
