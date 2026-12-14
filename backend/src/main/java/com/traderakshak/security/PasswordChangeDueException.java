package com.traderakshak.security;

/** The login still has a password somebody else knows. Until it is changed, nothing else works. */
public class PasswordChangeDueException extends RuntimeException {
    public static final String CODE = "PWD-001";
    public PasswordChangeDueException() { super("Please choose your own password first."); }
}
