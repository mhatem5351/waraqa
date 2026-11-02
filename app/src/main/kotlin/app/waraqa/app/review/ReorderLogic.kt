package app.waraqa.app.review

/** Moves one element, keeping the rest in order. Out-of-range moves leave the list unchanged. */
internal fun <T> MutableList<T>.moveItem(from: Int, to: Int) {
    if (from == to || from !in indices || to !in indices) return
    add(to, removeAt(from))
}

/**
 * Where a dragged thumbnail should sit. It takes a neighbour's slot once its centre passes that
 * neighbour's centre, the same threshold in both directions, so a slow drag can't flicker between slots.
 *
 * @param draggedCenter centre of the dragged item along the list
 * @param centers centre of each other visible item, paired with its index
 */
internal fun reorderTarget(currentIndex: Int, draggedCenter: Float, centers: List<Pair<Int, Float>>): Int {
    var target = currentIndex
    for ((index, center) in centers) {
        if (index > currentIndex && draggedCenter > center && index > target) target = index
        if (index < currentIndex && draggedCenter < center && (target == currentIndex || index < target)) target = index
    }
    return target
}
