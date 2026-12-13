package org.sagebionetworks.s3gateway.fetch;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;

/**
 * A response from storage.
 *
 * @param contentLength the length of this body (of the range, for a 206), or -1 when storage sent none
 * @param contentRange  the Content-Range header of a 206, else null
 */
public record FetchedObject(int statusCode, long contentLength, String contentRange, String contentType,
		InputStream body) implements Closeable {

	@Override
	public void close() throws IOException {
		if (body != null) {
			body.close();
		}
	}
}
