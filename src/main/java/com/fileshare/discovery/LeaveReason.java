package com.fileshare.discovery;

/** Why a device disappeared from the list. */
public enum LeaveReason {
    /** The device announced that it is shutting down. */
    GOODBYE,
    /** The device stopped announcing itself (crash, network loss, ...). */
    TIMEOUT
}