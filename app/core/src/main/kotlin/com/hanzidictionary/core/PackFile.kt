package com.hanzidictionary.core

/**
 * Whether an installed pack file is whole, against the size of the file it was copied from
 * ([bundled], null if unknown). Larger is whole too: Android adds an `android_metadata` table
 * on first open, which grows ids.db by a page. Only a cut-off copy is smaller.
 */
fun isPackFileWhole(installed: Long, bundled: Long?): Boolean = installed > 0 && installed >= (bundled ?: 0)
