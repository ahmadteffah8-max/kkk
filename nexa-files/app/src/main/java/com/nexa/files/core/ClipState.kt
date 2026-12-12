package com.nexa.files.core

/** In-memory clipboard for copy / cut / paste inside the app. */
object ClipState {
    var nodes: List<Node> = emptyList()
        private set
    var cut: Boolean = false
        private set

    fun set(n: List<Node>, cut: Boolean) { nodes = n; this.cut = cut }
    fun clear() { nodes = emptyList(); cut = false }
    fun has() = nodes.isNotEmpty()
}
