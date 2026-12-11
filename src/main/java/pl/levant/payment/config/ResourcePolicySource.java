package pl.levant.payment.config;

import java.io.IOException;
import java.io.InputStream;
import org.springframework.core.io.Resource;

final class ResourcePolicySource implements PolicySource {

  private final Resource resource;

  ResourcePolicySource(Resource resource) {
    this.resource = resource;
  }

  @Override
  public InputStream openStream() throws IOException {
    return resource.getInputStream();
  }
}
