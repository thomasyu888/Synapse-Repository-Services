package org.sagebionetworks.s3gateway.fetch;

import java.io.IOException;
import java.net.URI;

/** Reads a presigned URL Synapse issued. It adds no credentials: the URL carries its own signature. */
public interface ObjectFetcher {

	/**
	 * GET the URL, with the client's Range header (e.g. "bytes=0-99") when range is not null. Any status is returned,
	 * not thrown: the caller decides (a 403 can mean the URL expired). The caller closes the result.
	 */
	FetchedObject get(URI url, String range) throws IOException;
}
