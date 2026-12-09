package com.recon.recon.web;

public class ReconRunNotFoundException extends RuntimeException {
    public ReconRunNotFoundException(long id) {
        super("recon run " + id + " not found");
    }
}
