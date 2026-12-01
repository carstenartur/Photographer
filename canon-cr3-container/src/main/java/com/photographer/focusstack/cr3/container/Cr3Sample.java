package com.photographer.focusstack.cr3.container;

/** Absolute encoded extent; media decode time and duration are in track ticks, or -1 if absent. */
public record Cr3Sample(long offset, long size, long decodeTime, long duration) {}
