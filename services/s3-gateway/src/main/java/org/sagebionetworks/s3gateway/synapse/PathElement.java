package org.sagebionetworks.s3gateway.synapse;

/**
 * One element of GET /entity/{id}/path (an EntityHeader).
 *
 * @param type the concrete type, e.g. org.sagebionetworks.repo.model.Project
 */
public record PathElement(String id, String name, String type) {
}
