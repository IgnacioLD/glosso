package com.glosso.app

/**
 * The F-Droid build ships no Google libraries, so it installs nothing: sign-in
 * stays [UnavailableSignIn] and "Change phone" is hidden, and support links to
 * Ko-fi ([tipJar] stays null). It sells no patron pass either ([patronPass] stays
 * null): a patron there types a code.
 */
internal object Flavor {
    fun install() = Unit
}
