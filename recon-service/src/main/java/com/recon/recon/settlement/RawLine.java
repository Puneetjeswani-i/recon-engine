package com.recon.recon.settlement;

/** A line exactly as read from the file, with its physical line number (the header is line 1). */
public record RawLine(int lineNumber, String text) {
}
