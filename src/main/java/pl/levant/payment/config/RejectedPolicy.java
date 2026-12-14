package pl.levant.payment.config;

import tools.jackson.core.JacksonException;
import tools.jackson.core.TokenStreamLocation;

public final class RejectedPolicy extends RuntimeException {

  RejectedPolicy(String message, Throwable cause) {
    super(message, cause);
  }

  public String logReason() {
    Throwable cause = getCause();
    if (cause instanceof PolicySource.ReadFailure failure) {
      return failure.getMessage();
    }

    String type = cause.getClass().getSimpleName();
    if (cause instanceof JacksonException failure) {
      TokenStreamLocation location = failure.getLocation();
      if (location != null && location.getLineNr() > 0 && location.getColumnNr() > 0) {
        return type + " at line " + location.getLineNr() + ", column " + location.getColumnNr();
      }
    }
    return type;
  }
}
