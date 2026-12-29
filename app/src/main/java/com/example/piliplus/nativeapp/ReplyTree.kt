package com.example.piliplus.nativeapp

internal data class ThreadRow(val reply: Reply, val depth: Int = 0, val descendants: Int = 0, val folded: Boolean = false)

/**
 * Group only visible rows. Missing and filtered ancestors never leak text into the tree.
 * A later page can complete a chain. Use iterative preorder traversal so cycles and
 * arbitrarily deep conversations cannot overflow the stack.
 */
internal fun threadRows(rows: List<Reply>, root: Long, threshold: Int, expanded: Set<Long>, target: Long?): List<ThreadRow> {
    if (threshold == 0) return rows.map { ThreadRow(it) }
    val byId = rows.indices.filter { rows[it].id > 0 }.associateBy { rows[it].id }
    val children = Array(rows.size) { mutableListOf<Int>() }
    val roots = mutableListOf<Int>()
    for ((index, reply) in rows.withIndex()) {
        val parent = byId[reply.parent]
        if (parent == null || reply.parent == root || parent == index) roots += index
        else children[parent] += index
    }
    val order = mutableListOf<ThreadRow>()
    val visited = BooleanArray(rows.size)
    val stack = ArrayDeque<Pair<Int, Int>>()
    fun visit(index: Int) {
        if (visited[index]) return
        stack.addLast(index to 0)
        while (stack.isNotEmpty()) {
            val (i, depth) = stack.removeLast()
            if (visited[i]) continue
            visited[i] = true
            order += ThreadRow(rows[i], depth)
            for (child in children[i].asReversed()) stack.addLast(child to depth + 1)
        }
    }
    roots.forEach(::visit)
    // A malformed cycle can have no natural root.
    rows.indices.forEach(::visit)
    val result = mutableListOf<ThreadRow>()
    var index = 0
    while (index < order.size) {
        val row = order[index++]
        if (row.depth != threshold) {
            result += row
            continue
        }
        var end = index
        var reveal = row.reply.id in expanded
        while (end < order.size && order[end].depth > threshold) {
            if (order[end].reply.id == target) reveal = true
            end++
        }
        result += row.copy(descendants = end - index, folded = !reveal && end > index)
        if (!reveal) index = end
    }
    return result
}
