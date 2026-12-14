package pl.levant.payment.config;

import java.io.IOException;
import java.io.InputStream;

@FunctionalInterface
interface PolicySource {

  InputStream openStream() throws IOException;

  /** A source failure with a diagnostic safe to include in operator logs. */
  final class ReadFailure extends IOException {

    ReadFailure(String diagnostic, Throwable cause) {
      super(diagnostic, cause);
    }
  }
}
