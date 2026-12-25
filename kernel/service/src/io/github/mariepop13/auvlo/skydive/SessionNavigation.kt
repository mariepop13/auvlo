package io.github.mariepop13.auvlo.skydive

internal enum class SessionNavigation {
    HOME, KEEP_CURRENT;

    fun onStart(goHome: () -> Boolean) {
        if (this == HOME) check(goHome())
    }

    companion object {
        fun resolve(task: String, returnToCaller: Boolean) =
            if (task.isEmpty() && returnToCaller) KEEP_CURRENT else HOME
    }
}
