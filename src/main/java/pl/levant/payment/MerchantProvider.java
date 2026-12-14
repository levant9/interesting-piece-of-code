package pl.levant.payment;

@FunctionalInterface
public interface MerchantProvider {

  boolean isBlocked(String merchantId) throws Exception;
}
