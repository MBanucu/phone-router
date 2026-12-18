package dev.mbanucu.phonerouter.core.auth;

import java.util.Base64;
import java.util.Optional;

/** JVM tests for first-start directory token provisioning (plaintext once, hash at rest). */
public final class DirectoryTokenProvisionerTest {
  public static void main(String[] args) {
    firstStartGeneratesTokenAndStoresOnlyItsHash();
    secondStartReturnsNoPlaintextAndKeepsHash();
    existingHashIsNotReplaced();
    provisionedTokenVerifiesAgainstStoredHash();
    rotateReplacesHashAndInvalidatesOldToken();
    System.out.println("PASS DirectoryTokenProvisionerTest");
  }

  private static void firstStartGeneratesTokenAndStoresOnlyItsHash() {
    MemoryStore store = new MemoryStore();

    Optional<String> issued = DirectoryTokenProvisioner.provisionIfMissing(store);

    assertTrue(issued.isPresent(), "first start must issue a directory token");
    String token = issued.get();
    assertEquals(32, Base64.getUrlDecoder().decode(token).length);
    assertTrue(store.hash != null && !store.hash.isBlank(), "hash must be stored");
    assertEquals(GadgetToken.hash(token), store.hash);
    assertTrue(!store.hash.equals(token), "only the hash may be stored");
  }

  private static void secondStartReturnsNoPlaintextAndKeepsHash() {
    MemoryStore store = new MemoryStore();
    String firstToken = DirectoryTokenProvisioner.provisionIfMissing(store).orElseThrow();
    String storedHash = store.hash;

    Optional<String> second = DirectoryTokenProvisioner.provisionIfMissing(store);

    assertEquals(Optional.empty(), second);
    assertEquals(storedHash, store.hash);
    assertTrue(!storedHash.equals(firstToken), "stored hash must differ from token");
  }

  private static void existingHashIsNotReplaced() {
    MemoryStore store = new MemoryStore();
    store.hash = GadgetToken.hash("preprovisioned-token");

    Optional<String> issued = DirectoryTokenProvisioner.provisionIfMissing(store);

    assertEquals(Optional.empty(), issued);
    assertEquals(GadgetToken.hash("preprovisioned-token"), store.hash);
  }

  private static void provisionedTokenVerifiesAgainstStoredHash() {
    MemoryStore store = new MemoryStore();
    String token = DirectoryTokenProvisioner.provisionIfMissing(store).orElseThrow();

    assertTrue(GadgetToken.verify(token, store.hash), "provisioned token must verify");
  }

  private static void rotateReplacesHashAndInvalidatesOldToken() {
    MemoryStore store = new MemoryStore();
    String oldToken = DirectoryTokenProvisioner.provisionIfMissing(store).orElseThrow();

    String rotated = DirectoryTokenProvisioner.rotate(store);

    assertTrue(!oldToken.equals(rotated), "rotation must generate a new token");
    assertEquals(GadgetToken.hash(rotated), store.hash);
    assertTrue(!GadgetToken.verify(oldToken, store.hash), "old token must stop verifying");
    assertTrue(GadgetToken.verify(rotated, store.hash), "new token must verify");
    assertTrue(!store.hash.equals(rotated), "only the hash may be stored");
  }

  private static final class MemoryStore implements DirectoryTokenProvisioner.TokenHashStore {
    private String hash;

    @Override
    public Optional<String> readTokenHash() {
      return Optional.ofNullable(hash);
    }

    @Override
    public void writeTokenHash(String tokenHash) {
      this.hash = tokenHash;
    }
  }

  private static void assertTrue(boolean condition, String message) {
    if (!condition) {
      throw new AssertionError(message);
    }
  }

  private static void assertEquals(Object expected, Object actual) {
    if (expected == null ? actual != null : !expected.equals(actual)) {
      throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
    }
  }
}
