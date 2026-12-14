package pl.levant.payment;

@FunctionalInterface
public interface ScoreProvider {

  int lookup(String reference) throws Exception;

  static int requireValidScore(int score) {
    if (score < 0 || score > 100) {
      throw new IllegalStateException("Verification score outside the permitted range");
    }
    return score;
  }
}
