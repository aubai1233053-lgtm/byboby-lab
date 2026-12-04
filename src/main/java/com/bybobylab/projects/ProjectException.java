package com.bybobylab.projects;

/** A project operation failed. The message is written for the user and can be shown as it is. */
public final class ProjectException extends RuntimeException {
    public ProjectException(String message) { super(message); }

    public ProjectException(String message, Throwable cause) { super(message, cause); }
}
