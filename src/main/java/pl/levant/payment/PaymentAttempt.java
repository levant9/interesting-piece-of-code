package pl.levant.payment;

import java.util.Currency;
import java.util.regex.Pattern;

public record PaymentAttempt(
    String reference, long amountMinor, Currency currency, String merchantId) {

  private static final int MAX_IDENTIFIER_LENGTH = 64;
  private static final Pattern IDENTIFIER = Pattern.compile("[A-Z][A-Z0-9]*(?:-[A-Z0-9]+)+");

  public PaymentAttempt {
    requireIdentifier(reference, "reference");
    requireIdentifier(merchantId, "merchantId");
    if (currency == null || currency.getDefaultFractionDigits() < 0) {
      throw new IllegalArgumentException("currency must have a defined minor unit");
    }
    if (amountMinor <= 0) {
      throw new IllegalArgumentException("amountMinor must be positive");
    }
  }

  private static void requireIdentifier(String value, String field) {
    if (value == null
        || value.length() > MAX_IDENTIFIER_LENGTH
        || !IDENTIFIER.matcher(value).matches()) {
      throw new IllegalArgumentException(
          field
              + " must match "
              + IDENTIFIER.pattern()
              + " and be at most "
              + MAX_IDENTIFIER_LENGTH
              + " characters");
    }
  }
}
