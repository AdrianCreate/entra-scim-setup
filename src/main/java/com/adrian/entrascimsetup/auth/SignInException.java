package com.adrian.entrascimsetup.auth;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A sign-in that did not complete. */
class SignInException extends RuntimeException {

    private static final Pattern MICROSOFT_CODE = Pattern.compile("AADSTS\\d+");

    private final String errorCode;
    private final String browserMessage;

    /** @param message our own text; it is also shown to the admin */
    SignInException(String errorCode, String message) {
        this(errorCode, message, message);
    }

    private SignInException(String errorCode, String message, String browserMessage) {
        super(message);
        this.errorCode = errorCode;
        this.browserMessage = browserMessage;
    }

    /**
     * Microsoft's text can contain account names, and the browser gets our message in the address, which
     * ends up in its history. So the text is only for the log, and the browser gets the codes.
     */
    static SignInException fromMicrosoft(String error, String description) {
        Matcher code = MICROSOFT_CODE.matcher(description);
        String codes = (error.matches("[A-Za-z0-9_]{1,50}") ? error : "unknown error")
                + (code.find() ? ", " + code.group() : "");
        return new SignInException(error, description,
                "Microsoft did not complete the sign-in (" + codes + "). The app's log has the details.");
    }

    String getErrorCode() {
        return errorCode;
    }

    /** Safe to put into an address. */
    String getBrowserMessage() {
        return browserMessage;
    }
}
