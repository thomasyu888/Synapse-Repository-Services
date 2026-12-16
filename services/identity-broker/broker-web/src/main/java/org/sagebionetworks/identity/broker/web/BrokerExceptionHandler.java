package org.sagebionetworks.identity.broker.web;

import java.lang.System.Logger;
import java.lang.System.Logger.Level;

import org.sagebionetworks.identity.broker.service.BrokerException;
import org.sagebionetworks.identity.jwt.LoginTokenException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Every refusal as {@code {"code", "reason"}} with the contract's status. */
@RestControllerAdvice
public class BrokerExceptionHandler {

	private static final Logger LOG = System.getLogger(BrokerExceptionHandler.class.getName());

	@ExceptionHandler(BrokerException.class)
	public ResponseEntity<ErrorBody> broker(BrokerException e) {
		ResponseEntity.BodyBuilder b = ResponseEntity.status(e.getStatus());
		if (e.getStatus() == 401 && BrokerException.UNAUTHORIZED.equals(e.getCode())) {
			b.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"identity-broker\"");
		}
		return b.body(new ErrorBody(e.getCode(), e.getMessage()));
	}

	@ExceptionHandler(LoginTokenException.class)
	public ResponseEntity<ErrorBody> loginToken(LoginTokenException e) {
		ResponseEntity.BodyBuilder b = ResponseEntity.status(e.getHttpStatus());
		if (e.getHttpStatus() == 401) {
			b.header(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");
		}
		return b.body(new ErrorBody(e.getCode(), e.getMessage()));
	}

	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ErrorBody> unreadable(HttpMessageNotReadableException e) {
		return ResponseEntity.status(HttpStatus.BAD_REQUEST)
				.body(new ErrorBody(BrokerException.INVALID_REQUEST, "The request body is not valid JSON"));
	}

	@ExceptionHandler(Exception.class)
	public ResponseEntity<ErrorBody> unexpected(Exception e) {
		LOG.log(Level.ERROR, "Unexpected error: " + e.getMessage(), e);
		return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
				.body(new ErrorBody("INTERNAL", "Unexpected error"));
	}
}
