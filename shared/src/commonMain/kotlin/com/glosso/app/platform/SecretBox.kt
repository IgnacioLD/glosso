package com.glosso.app.platform

/**
 * Wraps a secret before it goes into a [KeyValueStore] (the learner's own model key, the
 * Pro code). On Android the wrapping key lives in the system keystore and never leaves it,
 * so a copy of the app's files is not a copy of the secret. Null from [sealSecret] means the
 * device could not wrap it: the caller then does not keep it. Null from [openSecret] means
 * what was stored cannot be read any more (another device's file): treat it as absent.
 */
expect fun sealSecret(plain: String): String?

expect fun openSecret(sealed: String): String?
