package com.jaworski.serialprotocol.service.enc;

/** The file is not a usable S-57 base cell; the message says why in words an operator can act on. */
class S57Exception extends Exception {

    S57Exception(String message) {
        super(message);
    }

    S57Exception(String message, Throwable cause) {
        super(message, cause);
    }
}
