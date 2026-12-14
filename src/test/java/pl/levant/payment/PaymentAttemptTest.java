package pl.levant.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Currency;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class PaymentAttemptTest {

  private static final Currency GBP = Currency.getInstance("GBP");

  @ParameterizedTest
  @MethodSource("validIdentifiers")
  void givenValidIdentifiers_whenCreatingPaymentAttempt_thenKeepsBothValues(String identifier) {
    // given
    long amountMinor = 4999;

    // when
    PaymentAttempt attempt = new PaymentAttempt(identifier, amountMinor, GBP, identifier);

    // then
    assertThat(attempt)
        .extracting(PaymentAttempt::reference, PaymentAttempt::merchantId)
        .containsExactly(identifier, identifier);
  }

  @ParameterizedTest
  @MethodSource("invalidIdentifiers")
  void givenInvalidIdentifier_whenCreatingPaymentAttempt_thenRejectsEitherField(String identifier) {
    // given
    String validReference = "ABC-123";
    String validMerchantId = "SHOP-42";

    // when
    Throwable badReference =
        catchThrowable(() -> new PaymentAttempt(identifier, 4999, GBP, validMerchantId));
    Throwable badMerchantId =
        catchThrowable(() -> new PaymentAttempt(validReference, 4999, GBP, identifier));

    // then
    assertThat(badReference)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("reference");
    assertThat(badMerchantId)
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageStartingWith("merchantId");
  }

  static Stream<String> validIdentifiers() {
    return Stream.of("A-1", "ABC-12-X9", "A".repeat(62) + "-1");
  }

  static Stream<String> invalidIdentifiers() {
    return Stream.of(
        null,
        "",
        "ABC123",
        "abc-123",
        "1ABC-123",
        "ABC-",
        "ABC--123",
        "ABC-12_3",
        "A".repeat(63) + "-1");
  }
}
