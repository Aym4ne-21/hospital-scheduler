package com.hospitalscheduler.repository;

/** SQL failures retain their original diagnostic cause. */
public class ExperimentRepositoryException extends RuntimeException {
    public ExperimentRepositoryException(String message, Throwable cause) {
        super(message, cause);
    }
}
