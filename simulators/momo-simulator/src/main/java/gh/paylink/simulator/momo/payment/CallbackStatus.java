package gh.paylink.simulator.momo.payment;

/** NOT_DUE until settled, DUE until the client accepts a callback, then DELIVERED or ABANDONED. */
public enum CallbackStatus { NOT_DUE, DUE, DELIVERED, ABANDONED }
