package org.sagebionetworks.s3gateway.synapse;

import java.util.List;

/**
 * One page of a folder's or project's children.
 *
 * @param nextPageToken what asks Synapse for the next page; null on the last page
 */
public record ChildrenPage(List<ChildInfo> children, String nextPageToken) {

	public ChildrenPage {
		children = List.copyOf(children);
	}
}
