package pl.levant.payment.config;

import java.io.IOException;
import java.util.Currency;
import org.springframework.boot.convert.DurationStyle;
import pl.levant.payment.PaymentPolicy;
import tools.jackson.core.JacksonException;
import tools.jackson.core.StreamReadFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.dataformat.yaml.YAMLMapper;

public final class YamlPolicyLoader {

  private final PolicySource source;
  private final YAMLMapper mapper =
      YAMLMapper.builder()
          .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
          .build();

  YamlPolicyLoader(PolicySource source) {
    this.source = source;
  }

  PaymentPolicy load() {
    try (var input = source.openStream()) {
      PolicyDocument document = mapper.readValue(input, PolicyDocument.class);
      return toPolicy(document);
    } catch (JacksonException exception) {
      throw new RejectedPolicy("Invalid policy YAML", exception);
    } catch (IOException exception) {
      throw new RejectedPolicy("Could not read the configured policy source", exception);
    } catch (IllegalArgumentException exception) {
      throw new RejectedPolicy("Invalid policy values", exception);
    }
  }

  private static PaymentPolicy toPolicy(PolicyDocument document) {
    if (document == null
        || document.allowedCurrency() == null
        || document.maxAmountMinor() == null
        || document.minVerificationScore() == null
        || document.evaluationTimeout() == null) {
      throw new IllegalArgumentException(
          "allowedCurrency, maxAmountMinor, minVerificationScore and evaluationTimeout are required");
    }
    return new PaymentPolicy(
        Currency.getInstance(document.allowedCurrency()),
        document.maxAmountMinor(),
        document.minVerificationScore(),
        DurationStyle.detectAndParse(document.evaluationTimeout()));
  }

  record PolicyDocument(
      String allowedCurrency,
      Long maxAmountMinor,
      Integer minVerificationScore,
      String evaluationTimeout) {}
}
