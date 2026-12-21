package com.glosso.app

/**
 * The F-Droid build ships no Google libraries, so it installs nothing: sign-in
 * stays [UnavailableSignIn] and "Change phone" is hidden, and support links to
 * Ko-fi ([tipJar] stays null). It sells no pass either ([patronPass] stays null), so
 * the tutor has no Pro here: more tutor time comes from the learner's own OpenRouter key.
 */
internal object Flavor {
    fun install() = Unit
}
