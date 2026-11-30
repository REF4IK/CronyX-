/* Local compatibility addition, Apache-2.0; see NOTICE and LICENSE. */
package io.github.itshedimisawi.vitro.internal.node

import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates

/**
 * Relative coordinate APIs require a shared Compose hierarchy. Separate Dialog / Popup roots
 * cannot use the activity's source even when both coordinate systems begin at (0, 0).
 *
 * This conservative backport skips unsupported cross-owner replay instead of guessing an offset
 * or invoking localPositionOf/localBoundingBoxOf on unrelated hierarchies.
 */
internal fun LayoutCoordinates.sharesRootWith(other: LayoutCoordinates): Boolean =
    isAttached && other.isAttached && findRootCoordinates() === other.findRootCoordinates()
