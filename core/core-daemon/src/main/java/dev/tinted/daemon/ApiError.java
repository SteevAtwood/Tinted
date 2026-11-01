package dev.tinted.daemon;

/** Every error the API can return. The codes are fixed, so no input can reach an error body. */
enum ApiError {
  BAD_REQUEST(400, "bad_request"),
  UNAUTHORIZED(401, "unauthorized"),
  FORBIDDEN(403, "forbidden"),
  NOT_FOUND(404, "not_found"),
  METHOD_NOT_ALLOWED(405, "method_not_allowed"),
  PAYLOAD_TOO_LARGE(413, "payload_too_large"),
  INTERNAL(500, "internal"),
  TIMEOUT(503, "timeout"),
  BUSY(503, "busy");

  final int status;
  final String code;

  ApiError(int status, String code) {
    this.status = status;
    this.code = code;
  }

  /** Control flow inside the request pipeline. Carries the error only, so no stack trace. */
  static final class Failure extends RuntimeException {
    private static final long serialVersionUID = 1L;

    final transient ApiError error;

    Failure(ApiError error) {
      super(error.code, null, false, false);
      this.error = error;
    }
  }
}
