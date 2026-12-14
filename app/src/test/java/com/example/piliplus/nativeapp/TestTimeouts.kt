package com.example.piliplus.nativeapp

/**
 * Upper bound for Compose waits in Robolectric tests. Shared CI runners are much slower than a
 * workstation, and fixed 4–10 second waits timed out on different tests from run to run.
 * Waits return as soon as their condition holds, so a passing test is not slowed down.
 */
const val UI_WAIT = 30_000L
