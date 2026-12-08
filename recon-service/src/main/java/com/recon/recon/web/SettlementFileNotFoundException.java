package com.recon.recon.web;

public class SettlementFileNotFoundException extends RuntimeException {
    public SettlementFileNotFoundException(long id) {
        super("settlement file " + id + " not found");
    }
}
