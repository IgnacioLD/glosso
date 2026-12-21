package com.glosso.app.platform

// shortcut: the secret is kept as it is in the app's own private storage, upgrade to the
// platform's key store (Keychain, a non-extractable WebCrypto key) before the tutor ships here.
actual fun sealSecret(plain: String): String? = plain

actual fun openSecret(sealed: String): String? = sealed
