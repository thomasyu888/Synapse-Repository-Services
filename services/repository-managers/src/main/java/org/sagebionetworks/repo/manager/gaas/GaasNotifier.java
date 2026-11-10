package org.sagebionetworks.repo.manager.gaas;

import java.util.List;
import java.util.Set;

import org.apache.commons.lang3.StringUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.sagebionetworks.repo.manager.MessageToUserAndBody;
import org.sagebionetworks.repo.manager.NotificationManager;
import org.sagebionetworks.repo.manager.UserManager;
import org.sagebionetworks.repo.model.AuthorizationConstants.BOOTSTRAP_PRINCIPAL;
import org.sagebionetworks.repo.model.UserInfo;
import org.sagebionetworks.repo.model.dbo.dao.dataaccess.GaasAuditEventDao;
import org.sagebionetworks.repo.model.gaas.GaasAuditEventType;
import org.sagebionetworks.repo.model.gaas.UdarPart;
import org.sagebionetworks.repo.model.gaas.UnifiedAccessRequest;
import org.sagebionetworks.repo.model.message.MessageToUser;
import org.sagebionetworks.repo.transactions.NewWriteTransaction;
import org.springframework.stereotype.Service;

/**
 * Tells a requester the decision on their unified access request (diagram steps 12 and 15).
 */
@Service
public class GaasNotifier {

	private static final Logger LOG = LogManager.getLogger(GaasNotifier.class);

	private final NotificationManager notificationManager;
	private final UserManager userManager;
	private final GaasAuditEventDao auditDao;

	public GaasNotifier(NotificationManager notificationManager, UserManager userManager, GaasAuditEventDao auditDao) {
		this.notificationManager = notificationManager;
		this.userManager = userManager;
		this.auditDao = auditDao;
	}

	/**
	 * Send the decision in its own transaction. It is called after the decision commits, when a joined
	 * transaction would never deliver the message; a failure is logged and does not affect the decision.
	 */
	@NewWriteTransaction
	public void sendDecision(UnifiedAccessRequest request) {
		try {
			UserInfo sender = userManager.getUserInfo(BOOTSTRAP_PRINCIPAL.DATA_ACCESS_NOTFICATIONS_SENDER.getPrincipalId());
			MessageToUser message = new MessageToUser()
					.setSubject("Your data access request " + request.getId() + " is " + request.getState())
					.setRecipients(Set.of(request.getCreatedBy()));
			notificationManager.sendNotifications(sender, List.of(new MessageToUserAndBody(message, body(request), "text/plain")));
			auditDao.create(request.getId(), GaasAuditEventType.RESEARCHER_NOTIFIED, sender.getId(), message.getSubject());
		} catch (RuntimeException e) {
			LOG.warn("Could not notify the requester of unified access request {}", request.getId(), e);
		}
	}

	static String body(UnifiedAccessRequest request) {
		StringBuilder body = new StringBuilder();
		body.append("Your unified data access request ").append(request.getId()).append(" (\"").append(request.getProjectTitle())
				.append("\") is ").append(request.getState()).append(".\n\n").append(StringUtils.defaultString(request.getStateReason())).append("\n\n");
		for (UdarPart part : request.getParts()) {
			body.append("- ").append(part.getAccessRequirementName()).append(" (").append(part.getDacName()).append("): ")
					.append(part.getReleasedState() == null ? part.getDecision() : part.getReleasedState()).append("\n");
		}
		if (request.getExpiresOn() != null) {
			body.append("\nAccess expires on ").append(request.getExpiresOn()).append(".\n");
		}
		return body.toString();
	}
}
