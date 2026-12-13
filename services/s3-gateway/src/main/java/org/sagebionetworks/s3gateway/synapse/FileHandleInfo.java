package org.sagebionetworks.s3gateway.synapse;

/**
 * The fields of a file handle the gateway reads.
 *
 * @param contentMd5 hex MD5 of the whole file, as Synapse recorded it; the gateway's ETag
 */
public record FileHandleInfo(String id, long contentSize, String contentMd5, String contentType, String fileName) {
}
