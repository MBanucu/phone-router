package dev.mbanucu.phonerouter.core.agent;

/** A supervised provider order could not start any provider before its deadline. */
public final class SupervisedOrderException extends RuntimeException {
  public SupervisedOrderException(String message) {
    super(message);
  }
}
