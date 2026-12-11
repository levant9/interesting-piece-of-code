package pl.levant.payment.config;

import java.io.IOException;
import java.io.InputStream;

@FunctionalInterface
interface PolicySource {

  InputStream openStream() throws IOException;
}
