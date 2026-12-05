package com.jobtracker.backend.privacy;

import java.io.IOException;

/**
 * An outgoing connection was refused by {@link EgressPolicy}. It extends IOException so
 * HTTP clients treat it like any other connection failure, which they already handle.
 */
public class BlockedEgressException extends IOException {

    public BlockedEgressException(String message) {
        super(message);
    }
}
